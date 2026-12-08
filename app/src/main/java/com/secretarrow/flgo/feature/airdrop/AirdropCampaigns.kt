package com.secretarrow.flgo.feature.airdrop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.CampaignPhase
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.LocalFlExtraColors

/**
 * Honest notice rendered with every UNSCORED campaign phase (binding copy):
 * activity earns nothing until the announced activation block.
 */
private const val UNSCORED_NOTICE =
    "Current phase: unscored opening — activity earns no vouchers until the announced " +
        "activation block (first eligible block 448,897)"

/** Campaign list: official phases with honest estimates, or loading / empty states. */
@Composable
internal fun CampaignsSection(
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
private fun SkeletonCard() {
    FlCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SkeletonLines(lines = 3)
        }
    }
}
