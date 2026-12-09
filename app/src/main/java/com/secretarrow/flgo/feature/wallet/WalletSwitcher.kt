package com.secretarrow.flgo.feature.wallet

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.MonoFamily
import com.secretarrow.flgo.core.util.Formatters

/**
 * Bundled state + callbacks of the inline manual wallet switcher that lives on
 * the active-wallet card. Switching stays manual end to end: the user opens
 * the picker, optionally searches, and taps exactly one wallet — nothing is
 * selected implicitly and batch creation never touches the active wallet.
 */
internal data class WalletSwitcherState(
    val accounts: List<WalletAccount>,
    val activeId: String?,
    val expanded: Boolean,
    val onToggle: () -> Unit,
    val onSwitch: (String) -> Unit,
)

/** Matches rendered before the picker asks the user to refine the search. */
private const val SWITCHER_PREVIEW_LIMIT = 30

/**
 * The manual wallet switcher: a "Switch wallet" toggle plus an inline panel
 * with its own search field, the nearest matches (up to [SWITCHER_PREVIEW_LIMIT]
 * rows) and the storage counter against the 1000-wallet cap. The panel keeps
 * the app's inline-first language (no dialogs, no snackbars); switching a
 * wallet updates the active card in place and the panel stays open so several
 * wallets can be compared back to back.
 */
@Composable
internal fun WalletSwitcher(
    state: WalletSwitcherState,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SwitcherToggle(state)
        AnimatedVisibility(visible = state.expanded) {
            WalletSwitcherPanel(state = state)
        }
    }
}

@Composable
private fun SwitcherToggle(state: WalletSwitcherState) {
    FlTextButton(
        text = if (state.expanded) "Hide wallet picker" else "Switch wallet",
        onClick = state.onToggle,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("toggle_switcher"),
    )
}

@Composable
private fun WalletSwitcherPanel(state: WalletSwitcherState) {
    var query by rememberSaveable { mutableStateOf("") }
    val trimmed = query.trim()
    val matches =
        remember(state.accounts, trimmed) {
            if (trimmed.isEmpty()) {
                state.accounts
            } else {
                state.accounts.filter { account ->
                    account.name.contains(trimmed, ignoreCase = true) ||
                        account.address.contains(trimmed, ignoreCase = true)
                }
            }
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text(text = "Search wallets") },
            placeholder = { Text(text = "Name or address") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear picker search")
                    }
                }
            },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("switcher_search"),
        )
        if (trimmed.isNotEmpty() && matches.isEmpty()) {
            InlineBanner(
                text = "No wallets match \"$trimmed\" — try a shorter name or address fragment.",
                severity = BannerSeverity.Info,
            )
        } else {
            SwitcherMatches(state = state, matches = matches)
        }
        Text(
            text = "${state.accounts.size} / ${WalletRepository.MAX_WALLETS} wallets stored",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Match rows (bounded preview) plus the refine hint when matches overflow. */
@Composable
private fun SwitcherMatches(
    state: WalletSwitcherState,
    matches: List<WalletAccount>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        matches.take(SWITCHER_PREVIEW_LIMIT).forEach { account ->
            SwitcherOptionRow(
                account = account,
                isActive = account.id == state.activeId,
                onClick = { state.onSwitch(account.id) },
            )
        }
    }
    if (matches.size > SWITCHER_PREVIEW_LIMIT) {
        Text(
            text =
                "${matches.size - SWITCHER_PREVIEW_LIMIT} more matches — " +
                    "refine the search to see them.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitcherOptionRow(
    account: WalletAccount,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    RoundedCornerShape(14.dp),
                ).border(
                    1.dp,
                    if (isActive) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    RoundedCornerShape(14.dp),
                ).clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("switcher_option_${account.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = account.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isActive) {
                    ActiveBadge()
                }
            }
            Text(
                text = Formatters.shortenAddress(account.address),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "${Formatters.formatFlop(account.balance?.freeFlop ?: "0")} FLOP",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFamily),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (isActive) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Currently active wallet",
                tint = MaterialTheme.colorScheme.tertiary,
            )
        }
    }
}
