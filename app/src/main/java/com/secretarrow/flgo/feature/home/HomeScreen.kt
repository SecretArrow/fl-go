package com.secretarrow.flgo.feature.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.CampaignPhase
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.core.designsystem.AddressChip
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.ErrorState
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlOutlinedButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.LoadingState
import com.secretarrow.flgo.core.designsystem.LocalFlExtraColors
import com.secretarrow.flgo.core.designsystem.MonoFamily
import com.secretarrow.flgo.core.designsystem.ProgressRing
import com.secretarrow.flgo.core.designsystem.StatCard
import com.secretarrow.flgo.core.util.Formatters
import com.secretarrow.flgo.core.util.copyToClipboard
import com.secretarrow.flgo.nav.Nav
import kotlinx.coroutines.delay

/**
 * Honest notice rendered on the campaign phase card while the testnet opening
 * is officially unscored (binding copy, same as the Airdrop tab).
 */
private const val UNSCORED_NOTICE =
    "Current phase: unscored opening — activity earns no vouchers until the announced " +
        "activation block (first eligible block 448,897)"

/** What actually counts during the unscored opening (binding copy). */
private const val WHAT_COUNTS_NOW =
    "What counts now: spend testnet FLOP on inference from independent miners — faucet " +
        "grants alone earn nothing."

/**
 * Home dashboard. The nav-level Scaffold already consumes window insets and
 * applies its innerPadding to NavDisplay, so this screen only adds ordinary
 * spacing (16.dp horizontal) — no second layer of system-bar padding.
 */
@Composable
fun HomeScreen(nav: Nav) {
    val viewModel: HomeViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    when (val s = state) {
        HomeUiState.Loading -> LoadingState(label = "Loading your FL dashboard…")
        is HomeUiState.Error -> ErrorState(message = s.message, onRetry = { viewModel.refresh() })
        is HomeUiState.Content ->
            HomeContent(
                state = s,
                nav = nav,
                onRefresh = viewModel::refresh,
            )
    }
}

@Composable
private fun HomeContent(
    state: HomeUiState.Content,
    nav: Nav,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    val now = rememberNowEpochMs()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (copied) {
            item(key = "copied-banner", contentType = "banner") {
                InlineBanner(text = "Address copied to clipboard.", severity = BannerSeverity.Success)
            }
        }
        if (!state.firstRunDone) {
            item(key = "first-run-banner", contentType = "banner") {
                InlineBanner(
                    text = "New to FLOP? Start with the official airdrop guide.",
                    severity = BannerSeverity.Info,
                    action = { FlTextButton(text = "Open guide", onClick = { nav.openGuide() }) },
                )
            }
        }
        if (state.offline) {
            item(key = "offline-banner", contentType = "banner") {
                InlineBanner(
                    text = "Offline — faucet status and network stats may be out of date.",
                    severity = BannerSeverity.Warning,
                    action = { FlTextButton(text = "Retry", onClick = onRefresh) },
                )
            }
        }
        item(key = "hero", contentType = "hero") {
            HeroCard(
                state = state,
                nav = nav,
                onRefresh = onRefresh,
                onCopyAddress = { address ->
                    copied = true
                    copyToClipboard(context, address)
                },
            )
        }
        item(key = "faucet-readiness", contentType = "faucet") {
            FaucetReadinessCard(state = state, nowEpochMs = now.value, onOpenWallet = { nav.openWallet() })
        }
        if (state.campaign != null || state.refreshing) {
            item(key = "campaign-phase", contentType = "campaign") {
                CampaignPhaseCard(state = state, onOpen = { nav.openAirdrop() })
            }
        }
        item(key = "tasks", contentType = "tasks") {
            TasksCard(state = state, onOpen = { nav.openAirdrop() })
        }
        item(key = "announcements", contentType = "announcements") {
            AnnouncementsPreviewCard(state = state, onOpen = { nav.openAirdrop() })
        }
        item(key = "quick-actions", contentType = "actions") {
            QuickActions(nav = nav)
        }
        item(key = "stats", contentType = "stats") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard(
                    label = "Head block",
                    value = state.headBlock?.toString() ?: "—",
                    supporting = "testnet.flopscan.io",
                    modifier = Modifier.weight(1f),
                )
                StatCard(
                    label = "Snapshot in",
                    value = "${state.snapshotDaysLeft}d",
                    supporting = "~28 Feb 2027",
                    modifier = Modifier.weight(1f),
                )
            }
        }
        item(key = "snapshot", contentType = "snapshot") {
            SnapshotCard(state = state)
        }
    }
}

@Composable
private fun HeroCard(
    state: HomeUiState.Content,
    nav: Nav,
    onRefresh: () -> Unit,
    onCopyAddress: (String) -> Unit,
) {
    val extra = LocalFlExtraColors.current
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    brush =
                        Brush.linearGradient(
                            colors =
                                listOf(
                                    extra.gradientStart.copy(alpha = 0.22f),
                                    extra.gradientEnd.copy(alpha = 0.10f),
                                ),
                        ),
                    shape = RoundedCornerShape(22.dp),
                ).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(22.dp))
                .padding(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "ACTIVE ACCOUNT",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (state.refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh balance and faucet status",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val account = state.account
            if (account == null) {
                Text(
                    text = "No wallet yet",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Create or import a testnet wallet to join the FLOP genesis airdrop.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlButton(text = "Create wallet", onClick = { nav.openCreateWallet() })
                    FlOutlinedButton(text = "Import wallet", onClick = { nav.openImportWallet() })
                }
            } else {
                Text(
                    text = account.name,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                AddressChip(address = account.address, onCopy = onCopyAddress)
                val balance = account.balance
                Text(
                    text =
                        if (balance != null) {
                            "${Formatters.formatFlop(balance.freeFlop)} FLOP"
                        } else {
                            "Balance not synced yet"
                        },
                    style = MaterialTheme.typography.headlineLarge.copy(fontFamily = MonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** Faucet readiness of the ACTIVE wallet: countdown or ready state + pools snapshot. */
@Composable
private fun FaucetReadinessCard(
    state: HomeUiState.Content,
    nowEpochMs: Long,
    onOpenWallet: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .clickable(onClick = onOpenWallet)
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Faucet readiness",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            state.faucet?.let { faucet ->
                Text(
                    text = if (faucet.funded) "Funded" else "Low balance",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (faucet.funded) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                )
            }
        }
        val account = state.account
        val eligibility = state.claimEligibility
        when {
            account == null ->
                Text(
                    text = "Create a wallet to claim testnet FLOP and track its cooldowns here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            eligibility == null && state.refreshing -> SkeletonLines(lines = 2)
            eligibility == null ->
                Text(
                    text = "Faucet readiness unknown — open the Wallet tab to check.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            eligibility.eligible ->
                Text(
                    text = "Ready to claim — ${eligibility.expectedKind} pool",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            else -> {
                val remaining =
                    eligibility.nextEligibleAtEpochMs?.let { nextAt -> Formatters.formatCountdown(nextAt - nowEpochMs) }
                Text(
                    text = if (remaining != null) "Next claim in $remaining" else eligibility.reason,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = eligibility.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val faucet = state.faucet
        when {
            faucet != null -> {
                Text(
                    text =
                        "Daily cap: ${Formatters.formatFlop(faucet.dailyCapUsedFlop.toString())} of " +
                            "${Formatters.formatFlop(faucet.dailyCapLimitFlop.toString())} FLOP used",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (faucet.queueWaiting != null) {
                    val capacity = faucet.queueCapacity?.let { " of $it" }.orEmpty()
                    Text(
                        text =
                            if (faucet.queueAccepting == false) {
                                "Claim queue full ($capacity) — the app retries automatically."
                            } else {
                                "Claim queue: ${faucet.queueWaiting} waiting$capacity."
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                faucet.refillPool?.let { pool ->
                    Text(
                        text = "Refill pool: ${Formatters.formatFlop(pool.remainingFlop.toString())} FLOP remaining",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = state.faucetSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.refreshing -> SkeletonLines(lines = 2)
            else ->
                Text(
                    text = "Faucet pools unknown — pull to refresh when back online.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        Row {
            FlOutlinedButton(text = "Open wallet tab", onClick = onOpenWallet)
        }
    }
}

/** Current campaign with its honest phase notice; tapping opens the Airdrop tab. */
@Composable
private fun CampaignPhaseCard(
    state: HomeUiState.Content,
    onOpen: () -> Unit,
) {
    val campaign = state.campaign
    if (campaign == null) {
        SkeletonCard()
        return
    }
    val extra = LocalFlExtraColors.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .clickable(onClick = onOpen)
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Current campaign",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            val statusColor =
                when (campaign.status) {
                    CampaignStatus.Active -> MaterialTheme.colorScheme.tertiary
                    CampaignStatus.Upcoming -> MaterialTheme.colorScheme.secondary
                    CampaignStatus.Completed -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            Text(
                text = campaign.status.name,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
                modifier =
                    Modifier
                        .background(statusColor.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Text(
                text = "PHASE: ${phaseLabel(campaign.phase)}",
                style = MaterialTheme.typography.labelSmall,
                color = if (campaign.phase == CampaignPhase.Unscored) extra.warning else MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .border(1.dp, extra.warning.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Text(
            text = campaign.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (campaign.phase == CampaignPhase.Unscored) {
            InlineBanner(text = UNSCORED_NOTICE, severity = BannerSeverity.Warning)
        }
        Text(
            text = WHAT_COUNTS_NOW,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        campaign.keyDates.take(2).forEach { date ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = date.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (campaign.estimate) {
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
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Open the Airdrop tab for the checklist",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun phaseLabel(phase: CampaignPhase): String =
    when (phase) {
        CampaignPhase.Unscored -> "unscored opening"
        CampaignPhase.Scored -> "scored vouchers"
        CampaignPhase.Completed -> "completed"
    }

/** Latest announcements with unseen badge; tapping opens the Airdrop tab. */
@Composable
private fun AnnouncementsPreviewCard(
    state: HomeUiState.Content,
    onOpen: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .clickable(onClick = onOpen)
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Announcements",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (state.unseenAnnouncements > 0) {
                Text(
                    text = "${state.unseenAnnouncements} new",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            state.announcements.isEmpty() && state.refreshing -> SkeletonLines(lines = 3)
            state.announcements.isEmpty() ->
                Text(
                    text = "No announcements yet — they land here when docs, releases or the faucet change.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            else ->
                state.announcements.forEach { announcement ->
                    AnnouncementPreviewRow(announcement = announcement)
                }
        }
    }
}

@Composable
private fun AnnouncementPreviewRow(announcement: Announcement) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!announcement.seen) {
            Box(
                modifier =
                    Modifier
                        .size(8.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
            )
        }
        Text(
            text = announcement.title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = Formatters.formatRelativeTime(announcement.publishedAtEpochMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Quick action chips (≥48dp targets): faucet claim, inference session, miners, AI, guide. */
@Composable
private fun QuickActions(nav: Nav) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        QuickActionChip(text = "Claim faucet", icon = Icons.Default.WaterDrop, onClick = { nav.openWallet() })
        QuickActionChip(text = "Run a session", icon = Icons.Default.MenuBook, onClick = { nav.openGuide() })
        QuickActionChip(text = "See miners", icon = Icons.Default.Memory, onClick = { nav.openStats() })
        QuickActionChip(text = "Ask AI", icon = Icons.Default.AutoAwesome, onClick = { nav.openAi() })
    }
}

@Composable
private fun QuickActionChip(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun TasksCard(
    state: HomeUiState.Content,
    onOpen: () -> Unit,
) {
    val fraction = if (state.tasksTotal == 0) 0f else state.tasksDone.toFloat() / state.tasksTotal
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .clickable(onClick = onOpen)
                .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            ProgressRing(fraction = fraction, modifier = Modifier.size(64.dp))
            Text(
                text = "${state.tasksDone}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "Airdrop tasks",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "${state.tasksDone} of ${state.tasksTotal} done",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SnapshotCard(state: HomeUiState.Content) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Genesis snapshot",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text =
                "The airdrop snapshot is expected around late February 2027, with genesis in Q1 2027. " +
                    "Finish every task and keep your wallet active before the window closes.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "${state.snapshotDaysLeft}",
                style = MaterialTheme.typography.headlineLarge.copy(fontFamily = MonoFamily),
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "days left",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        Text(
            text =
                "Countdown: " +
                    Formatters.formatCountdown(Formatters.snapshotTargetEpochMs - Formatters.epochOfNow()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Ticking wall clock (30s) so claim countdowns stay fresh without rapid recomposition. */
@Composable
private fun rememberNowEpochMs(): State<Long> {
    val now = remember { mutableStateOf(Formatters.epochOfNow()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now.value = Formatters.epochOfNow()
        }
    }
    return now
}

/** Pulsing placeholder lines for async sections (faucet, campaign, announcements). */
@Composable
private fun SkeletonLines(
    lines: Int,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.12f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900), RepeatMode.Reverse),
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
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(16.dp),
    ) {
        SkeletonLines(lines = 3)
    }
}
