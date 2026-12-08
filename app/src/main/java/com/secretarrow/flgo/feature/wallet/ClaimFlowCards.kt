package com.secretarrow.flgo.feature.wallet

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.MonoFamily

/** Callbacks the faucet claim flow can trigger, grouped to keep the composable signature small. */
internal data class ClaimFlowActions(
    val onBegin: () -> Unit,
    val onConfirm: () -> Unit,
    val onCancel: () -> Unit,
    val onDismiss: () -> Unit,
    val onOpenWeb: (String) -> Unit,
    val onOpenExplorer: (String) -> Unit,
)

/** Claim-flow surface: review card, claiming banner, typed outcome, web fallback. */
@Composable
internal fun ClaimFlowArea(
    claim: ClaimFlowUi,
    address: String?,
    actions: ClaimFlowActions,
) {
    when (claim) {
        ClaimFlowUi.Idle -> Unit
        ClaimFlowUi.Claiming ->
            InlineBanner(text = "Claiming from the faucet…", severity = BannerSeverity.Info)
        is ClaimFlowUi.Review ->
            ClaimReviewCard(
                review = claim,
                onConfirm = actions.onConfirm,
                onCancel = actions.onCancel,
            )
        is ClaimFlowUi.Outcome ->
            ClaimOutcomeCard(
                outcome = claim,
                address = address,
                onDismiss = actions.onDismiss,
                onOpenExplorer = actions.onOpenExplorer,
            )
        is ClaimFlowUi.NeedsWeb ->
            InlineBanner(
                text = claim.message,
                severity = BannerSeverity.Warning,
                action = { FlTextButton(text = "Open web faucet", onClick = { actions.onOpenWeb(claim.url) }) },
            )
        is ClaimFlowUi.Failed ->
            InlineBanner(
                text = claim.message,
                severity = BannerSeverity.Error,
                action = {
                    Row {
                        FlTextButton(text = "Retry", onClick = actions.onBegin)
                        FlTextButton(text = "Dismiss", onClick = actions.onDismiss)
                    }
                },
            )
    }
}

/** Pre-claim review card — the claim only runs after the user confirms here. */
@Composable
private fun ClaimReviewCard(
    review: ClaimFlowUi.Review,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .animateContentSize()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
                .padding(16.dp)
                .testTag("claim_review"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Review faucet claim",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        ReviewRow(label = "Address", value = review.address, mono = true)
        ReviewRow(label = "Expected grant", value = review.expectedGrant)
        ReviewRow(label = "This wallet", value = review.expectedForWallet)
        ReviewRow(label = "Cooldown", value = review.cooldownText)
        if (!review.eligible) {
            InlineBanner(
                text = "The local estimate says this wallet is not eligible yet — the faucet will most likely refuse the claim.",
                severity = BannerSeverity.Warning,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlButton(
                text = "Confirm claim",
                onClick = onConfirm,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag("claim_confirm"),
            )
            FlTextButton(text = "Cancel", onClick = onCancel)
        }
    }
}

@Composable
private fun ReviewRow(
    label: String,
    value: String,
    mono: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style =
                MaterialTheme.typography.bodyMedium.let { style ->
                    if (mono) style.copy(fontFamily = MonoFamily) else style
                },
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Typed outcome card: Granted (amount + tx + explorer), Refused, Unknown, web. */
@Composable
private fun ClaimOutcomeCard(
    outcome: ClaimFlowUi.Outcome,
    address: String?,
    onDismiss: () -> Unit,
    onOpenExplorer: (String) -> Unit,
) {
    val record = outcome.record
    val (container, content) =
        when (record.kind) {
            ClaimOutcomeKind.Granted ->
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f) to MaterialTheme.colorScheme.tertiary
            ClaimOutcomeKind.Refused -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
            ClaimOutcomeKind.Unknown, ClaimOutcomeKind.RequiresWeb ->
                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) to MaterialTheme.colorScheme.primary
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .animateContentSize()
                .background(container, RoundedCornerShape(18.dp))
                .border(1.dp, content.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = outcome.message,
            style = MaterialTheme.typography.titleSmall,
            color = content,
        )
        if (record.kind == ClaimOutcomeKind.Granted) {
            record.txHash?.let { hash ->
                Text(
                    text = "Tx: ${hash.take(10)}…${hash.takeLast(8)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                    color = content,
                )
            }
            if (address != null) {
                FlTextButton(text = "View on explorer", onClick = { onOpenExplorer(address) })
            }
        }
        if (record.kind == ClaimOutcomeKind.Unknown) {
            Text(
                text = "The app keeps the exact nonce and signature and retries the same request in the background.",
                style = MaterialTheme.typography.bodySmall,
                color = content.copy(alpha = 0.8f),
            )
        }
        FlTextButton(text = "Dismiss", onClick = onDismiss)
    }
}
