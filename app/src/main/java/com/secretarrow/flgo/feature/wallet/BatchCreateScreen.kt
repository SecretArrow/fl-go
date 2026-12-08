package com.secretarrow.flgo.feature.wallet

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlOutlinedButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.MonoFamily

/**
 * Batch create: 1–50 wallets per run with a 12/24-word phrase each, a name
 * prefix and live cap tracking. Creation runs in chunks of 10 with a
 * determinate progress bar and can be stopped between chunks. The active
 * wallet is never changed by batch creation.
 */
@Composable
fun BatchCreateScreen() {
    val viewModel: BatchCreateViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Batch create wallets",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        InlineBanner(
            text =
                "Every new wallet gets its own unique recovery phrase, encrypted on this device. " +
                    "Batch creation never changes the active wallet and runs in chunks of 10 so you can stop anytime.",
            severity = BannerSeverity.Info,
        )

        // Live cap tracking
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                    .padding(16.dp)
                    .testTag("batch_cap_card"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Wallet storage",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "${state.walletCount} / ${state.maxWallets} used",
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = MonoFamily),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "${state.remainingToCap} slots remaining to the cap",
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (state.remainingToCap == 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        }

        // Batch size selector (1..50)
        Text(
            text = "How many wallets? (1–50)",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 25, 50).forEach { quick ->
                FilterChip(
                    selected = state.count == quick,
                    onClick = { viewModel.setCount(quick) },
                    enabled = !state.running && quick <= state.remainingToCap,
                    label = { Text(text = "$quick") },
                )
            }
        }
        Slider(
            value = state.count.toFloat(),
            onValueChange = { viewModel.setCount(it.toInt()) },
            valueRange = 1f..BatchCreateViewModel.MAX_BATCH.toFloat(),
            steps = BatchCreateViewModel.MAX_BATCH - 2,
            enabled = !state.running,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("batch_count_slider"),
        )
        Text(
            text = "Batch size: ${state.count}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Phrase length
        Text(
            text = "Recovery phrase length",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.words == 12,
                onClick = { viewModel.setWords(12) },
                enabled = !state.running,
                label = { Text(text = "12 words") },
            )
            FilterChip(
                selected = state.words == 24,
                onClick = { viewModel.setWords(24) },
                enabled = !state.running,
                label = { Text(text = "24 words") },
            )
        }

        OutlinedTextField(
            value = state.namePrefix,
            onValueChange = viewModel::onNamePrefixChange,
            singleLine = true,
            enabled = !state.running,
            label = { Text(text = "Name prefix") },
            placeholder = { Text(text = "Wallet") },
            supportingText = { Text(text = "Wallets are named prefix + number, e.g. \"Wallet 1\"") },
            modifier = Modifier.fillMaxWidth(),
        )

        state.error?.let { error ->
            InlineBanner(
                text = error,
                severity = BannerSeverity.Error,
                action = { FlTextButton(text = "Dismiss", onClick = viewModel::dismissError) },
            )
        }

        // Determinate, cancellable progress
        AnimatedVisibility(visible = state.running) {
            Column(
                modifier = Modifier.animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Creating ${state.created} of ${state.total} wallets…",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                LinearProgressIndicator(
                    progress = {
                        if (state.total <= 0) 0f else state.created.toFloat() / state.total.toFloat()
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("batch_progress"),
                )
                FlOutlinedButton(
                    text = "Stop",
                    onClick = viewModel::cancel,
                    enabled = state.running,
                )
            }
        }

        // Completion summary
        AnimatedVisibility(visible = state.finished && !state.running) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .animateContentSize()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                        .padding(16.dp)
                        .testTag("batch_summary"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text =
                        if (state.cancelled) {
                            "Stopped early"
                        } else {
                            "Batch complete"
                        },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Created ${state.createdCount} wallets",
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = MonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                state.firstNewAddress?.let { address ->
                    Text(
                        text = "First new address",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = address,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(2.dp))
                FlOutlinedButton(
                    text = "Create another batch",
                    onClick = viewModel::reset,
                    enabled = state.remainingToCap > 0,
                )
            }
        }

        if (!state.running && !state.finished) {
            if (state.remainingToCap == 0) {
                InlineBanner(
                    text =
                        "Wallet cap reached (${state.maxWallets}/${state.maxWallets}) — delete a wallet before creating more.",
                    severity = BannerSeverity.Warning,
                )
            }
            FlButton(
                text = "Create ${state.count} wallets",
                onClick = viewModel::start,
                enabled = state.canStart,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("batch_start"),
            )
        }
    }
}
