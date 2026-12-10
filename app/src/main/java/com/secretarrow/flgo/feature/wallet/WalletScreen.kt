package com.secretarrow.flgo.feature.wallet

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.secretarrow.flgo.core.data.model.ClaimEligibility
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.designsystem.AddressChip
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.EmptyState
import com.secretarrow.flgo.core.designsystem.ErrorState
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlOutlinedButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.LocalFlExtraColors
import com.secretarrow.flgo.core.designsystem.MonoFamily
import com.secretarrow.flgo.core.designsystem.SectionHeader
import com.secretarrow.flgo.core.designsystem.StatCard
import com.secretarrow.flgo.core.util.Formatters
import com.secretarrow.flgo.core.util.copyToClipboard
import com.secretarrow.flgo.nav.Nav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val EXPLORER_URL = "https://testnet.flopscan.io"

/** Eligibility engine kind for a claim after the first grant (FaucetRepositoryImpl wording). */
private const val MODE_REFILL = "refill"

/** Explorer page of one account (granted faucet transfers show up there too). */
private fun explorerAccountUrl(address: String): String = "$EXPLORER_URL/account/$address"

/** Wallet tab: active wallet header, searchable wallet list and the faucet section. */
@Composable
fun WalletScreen(nav: Nav) {
    val viewModel: WalletViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    when (val s = state) {
        WalletUiState.Loading -> WalletListSkeleton()
        is WalletUiState.Error -> ErrorState(message = s.message, onRetry = { viewModel.refresh() })
        is WalletUiState.Content -> WalletContent(state = s, nav = nav, viewModel = viewModel)
    }
}

@Composable
private fun WalletContent(
    state: WalletUiState.Content,
    nav: Nav,
    viewModel: WalletViewModel,
) {
    val context = LocalContext.current
    val nowMs by rememberNowEpochMs()
    var copied by remember { mutableStateOf(false) }
    var bookExported by remember { mutableStateOf<Boolean?>(null) }
    var faucetExpanded by rememberSaveable { mutableStateOf(false) }
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var switcherExpanded by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    LazyColumn(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("wallet_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (copied) {
            item(key = "copied-banner", contentType = "banner") {
                InlineBanner(text = "Address copied to clipboard.", severity = BannerSeverity.Success)
            }
        }
        bookExported?.let { ok ->
            item(key = "book-banner", contentType = "banner") {
                InlineBanner(
                    text =
                        if (ok) {
                            "Address book copied to the clipboard as JSON — addresses and names " +
                                "only, never secrets."
                        } else {
                            "Could not copy the address book — please try again."
                        },
                    severity = if (ok) BannerSeverity.Success else BannerSeverity.Error,
                    action = { FlTextButton(text = "Dismiss", onClick = { bookExported = null }) },
                )
            }
        }
        item(key = "header", contentType = "header") { WalletHeaderItem(state = state) }
        item(key = "claim-flow", contentType = "claim") {
            ClaimFlowArea(
                claim = state.claim,
                address = state.activeAccount?.address,
                actions =
                    ClaimFlowActions(
                        onBegin = viewModel::beginClaim,
                        onConfirm = viewModel::confirmClaim,
                        onCancel = viewModel::dismissClaim,
                        onDismiss = viewModel::dismissClaim,
                        onOpenWeb = { url -> nav.openExternal(url) },
                        onOpenExplorer = { address -> nav.openExternal(explorerAccountUrl(address)) },
                    ),
            )
        }
        if (state.offline) {
            item(key = "offline-banner", contentType = "banner") {
                InlineBanner(
                    text = "Offline — balances and faucet status may be stale.",
                    severity = BannerSeverity.Warning,
                    action = { FlTextButton(text = "Retry", onClick = viewModel::refresh) },
                )
            }
        }
        state.actionError?.let { message ->
            item(key = "action-error", contentType = "banner") {
                InlineBanner(
                    text = message,
                    severity = BannerSeverity.Error,
                    action = { FlTextButton(text = "Dismiss", onClick = viewModel::clearActionError) },
                )
            }
        }
        state.activeAccount?.let { active ->
            item(key = "active-wallet", contentType = "active-wallet") {
                ActiveWalletCard(
                    account = active,
                    nowMs = nowMs,
                    claimPrediction = state.claimPrediction,
                    switcher =
                        WalletSwitcherState(
                            accounts = state.accounts,
                            activeId = active.id,
                            expanded = switcherExpanded,
                            onToggle = { switcherExpanded = !switcherExpanded },
                            onSwitch = { id -> viewModel.setActive(id) },
                        ),
                    onCopyAddress = { address ->
                        copied = true
                        copyToClipboard(context, address)
                    },
                    onClaim = viewModel::beginClaim,
                    onOpenDetails = { nav.openAccount(active.id) },
                )
            }
        }
        item(key = "actions", contentType = "actions") { WalletActionButtons(nav = nav) }
        if (state.accounts.isNotEmpty()) {
            item(key = "search", contentType = "search") {
                WalletSearchField(
                    query = state.searchQuery,
                    onQueryChange = viewModel::setSearch,
                )
            }
        }
        item(key = "faucet", contentType = "faucet") {
            FaucetSection(
                state = state,
                expanded = faucetExpanded,
                onToggle = { faucetExpanded = !faucetExpanded },
                onClaim = viewModel::beginClaim,
                onOpenWeb = { nav.openExternal(WalletViewModel.WEB_FAUCET_URL) },
                onRefresh = viewModel::refresh,
            )
        }
        if (state.accounts.isEmpty()) {
            item(key = "empty", contentType = "empty") {
                EmptyState(
                    title = "No wallets yet",
                    body = "No wallets yet — create or import one to get started. Batch create generates up to 50 at once.",
                    action = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlButton(text = "Create wallet", onClick = { nav.openCreateWallet() })
                            FlTextButton(text = "Import wallet", onClick = { nav.openImportWallet() })
                        }
                    },
                )
            }
        } else {
            item(key = "accounts-header", contentType = "header") {
                WalletListHeaderItem(
                    state = state,
                    onExport = {
                        // Fully in-app: serialize on IO, copy to the clipboard, report inline.
                        scope.launch {
                            bookExported = copyAddressBook(context, state.accounts)
                        }
                    },
                )
            }
            if (state.visibleAccounts.isEmpty()) {
                item(key = "no-match", contentType = "banner") {
                    InlineBanner(
                        text = "No wallets match \"${state.searchQuery}\" — try a shorter name or address fragment.",
                        severity = BannerSeverity.Info,
                    )
                }
            }
            items(
                items = state.visibleAccounts,
                key = { it.id },
                contentType = { "account" },
            ) { account ->
                WalletRow(
                    account = account,
                    isActive = account.id == state.activeAccount?.id,
                    renaming = renamingId == account.id,
                    confirmingDelete = deletingId == account.id,
                    actions =
                        WalletRowActions(
                            onSwitchActive = { viewModel.setActive(account.id) },
                            onOpenDetails = { nav.openAccount(account.id) },
                            onRequestRename = { renamingId = account.id },
                            onRenameSave = { name ->
                                viewModel.rename(account.id, name)
                                renamingId = null
                            },
                            onRenameCancel = { renamingId = null },
                            onRequestDelete = { deletingId = account.id },
                            onDeleteConfirm = {
                                viewModel.delete(account.id)
                                deletingId = null
                            },
                            onDeleteCancel = { deletingId = null },
                        ),
                )
            }
        }
    }
}

/** Screen header: title, sync indicator and the wallet-count badge. */
@Composable
private fun WalletHeaderItem(state: WalletUiState.Content) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Wallet",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        if (state.refreshing) {
            Text(
                text = "Syncing…",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = "${state.walletCount} / ${WalletRepository.MAX_WALLETS}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFamily),
            color = MaterialTheme.colorScheme.primary,
            modifier =
                Modifier
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        RoundedCornerShape(8.dp),
                    ).padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/** List header: count summary and the address-book export entry point. */
@Composable
private fun WalletListHeaderItem(
    state: WalletUiState.Content,
    onExport: () -> Unit,
) {
    SectionHeader(
        title = "Wallets",
        subtitle = "Tap a wallet to make it the active one",
        trailing = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        if (state.visibleAccounts.size == state.walletCount) {
                            "${state.walletCount}"
                        } else {
                            "${state.visibleAccounts.size} of ${state.walletCount}"
                        },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlTextButton(
                    text = "Export address book",
                    onClick = onExport,
                )
            }
        },
    )
}

/** Create / Import / Batch create quick actions. */
@Composable
private fun WalletActionButtons(nav: Nav) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FlOutlinedButton(
            text = "Create",
            onClick = { nav.openCreateWallet() },
            modifier = Modifier.weight(1f),
        )
        FlOutlinedButton(
            text = "Import",
            onClick = { nav.openImportWallet() },
            modifier = Modifier.weight(1f),
        )
        FlOutlinedButton(
            text = "Batch create",
            onClick = { nav.openBatchCreate() },
            modifier = Modifier.weight(1f),
        )
    }
}

/** Search field over wallet names and addresses. */
@Composable
private fun WalletSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        enabled = true,
        label = { Text(text = "Search wallets") },
        placeholder = { Text(text = "Name or address") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                }
            }
        },
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("wallet_search"),
    )
}

/**
 * Active wallet header: name, address, balance, claim-state chip, quick claim
 * and the inline manual wallet switcher ([WalletSwitcher]).
 */
@Composable
private fun ActiveWalletCard(
    account: WalletAccount,
    nowMs: Long,
    claimPrediction: ClaimEligibility?,
    switcher: WalletSwitcherState,
    onCopyAddress: (String) -> Unit,
    onClaim: () -> Unit,
    onOpenDetails: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .animateContentSize()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(16.dp)
                .testTag("active_wallet"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = account.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AddressChip(address = account.address, onCopy = onCopyAddress)
                Text(
                    text = "Free: ${Formatters.formatFlop(account.balance?.freeFlop ?: "0")} FLOP",
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = MonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(onClick = onOpenDetails) {
                Icon(
                    imageVector = Icons.Default.OpenInNew,
                    contentDescription = "Open wallet details",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        ClaimStateChip(claimState = account.claimState, nowMs = nowMs)
        ClaimModeChip(prediction = claimPrediction)
        FlOutlinedButton(
            text = "Claim faucet grant",
            onClick = onClaim,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("active_claim"),
        )
        WalletSwitcher(state = switcher)
    }
}

/** Claim-state chip with a live countdown to the next eligibility. */
@Composable
private fun ClaimStateChip(
    claimState: FaucetClaimState?,
    nowMs: Long,
) {
    val extra = LocalFlExtraColors.current
    val nextAt = claimState?.nextEligibleAtEpochMs
    val remaining = (nextAt ?: 0L) - nowMs
    val label =
        when {
            claimState == null -> "No claim yet"
            remaining > 0L -> "Next claim in ${Formatters.formatCountdown(remaining)}"
            claimState.refillEligible == true -> "Refill ready (spend detected)"
            else -> "Ready to claim"
        }
    val ready = claimState != null && remaining <= 0L
    val color = if (ready) MaterialTheme.colorScheme.tertiary else extra.warning
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        modifier =
            Modifier
                .background(color.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/**
 * Starter/refill prediction chip for the ACTIVE wallet's next claim — a local
 * estimate from the nine-rule engine, never a promise: the faucet server
 * makes the final call. Rendered only once a prediction exists; the reason
 * line names the honest blocker (or the expectation) underneath.
 */
@Composable
private fun ClaimModeChip(prediction: ClaimEligibility?) {
    if (prediction == null) return // Nothing computed yet — the readiness chip above stays the only signal.
    val color = MaterialTheme.colorScheme.primary
    val label =
        when (prediction.expectedKind) {
            MODE_REFILL -> "Predicted: refill grant"
            else -> "Predicted: starter grant"
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            modifier =
                Modifier
                    .testTag("claim_mode_chip")
                    .background(color.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                    .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Text(
            text = modeReason(prediction),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The honest one-line reason under the mode chip: the blocker when ineligible, else the expectation. */
private fun modeReason(prediction: ClaimEligibility): String =
    when {
        !prediction.eligible -> prediction.reason
        prediction.expectedKind == MODE_REFILL -> "Refill expected — the previous grant appears spent on inference."
        else -> "Starter grant expected — first claim for this wallet."
    }

/** Expandable faucet section: pools, caps, cooldown and the claim entry point. */
@Composable
private fun FaucetSection(
    state: WalletUiState.Content,
    expanded: Boolean,
    onToggle: () -> Unit,
    onClaim: () -> Unit,
    onOpenWeb: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Faucet",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val faucet = state.faucet
                Text(
                    text =
                        when {
                            faucet == null -> "Status not loaded yet"
                            faucet.funded -> "Funded · ${faucet.status}"
                            else -> "Low on funds · ${faucet.status}"
                        },
                    style = MaterialTheme.typography.labelMedium,
                    color =
                        when {
                            faucet == null -> MaterialTheme.colorScheme.onSurfaceVariant
                            faucet.funded -> MaterialTheme.colorScheme.tertiary
                            else -> LocalFlExtraColors.current.warning
                        },
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) "Collapse faucet details" else "Expand faucet details",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val faucet = state.faucet
                if (faucet == null) {
                    InlineBanner(
                        text = "Faucet status has not loaded yet — check your connection.",
                        severity = BannerSeverity.Warning,
                        action = { FlTextButton(text = "Retry", onClick = onRefresh) },
                    )
                } else {
                    FaucetStatusBody(faucet = faucet)
                }
                if (state.autoClaimEnabled) {
                    InlineBanner(
                        text = "Auto-claim is ON — the app claims for the active wallet when eligible. Captcha-gated pools are never auto-claimed.",
                        severity = BannerSeverity.Info,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlButton(
                        text = "Claim",
                        onClick = onClaim,
                        enabled = state.activeAccount != null,
                        modifier = Modifier.weight(1f),
                    )
                    FlOutlinedButton(
                        text = "Open web faucet",
                        onClick = onOpenWeb,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun FaucetStatusBody(faucet: FaucetStatusSnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                label = "Faucet balance",
                value = "${faucet.balanceFlop} FLOP",
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = "Daily cap",
                value = "${faucet.dailyCapUsedFlop} / ${faucet.dailyCapLimitFlop} FLOP",
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                label = "Starter pool",
                value = "${faucet.ordinaryStarterPool?.remainingFlop ?: faucet.dailyCapRemainingFlop} FLOP left",
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = "Refill pool",
                value = "${faucet.refillPool?.remainingFlop ?: "-"} FLOP left",
                modifier = Modifier.weight(1f),
            )
        }
        val perClient = faucet.perClient
        val caps =
            if (perClient != null) {
                "${perClient.ipGrantsPerDay} grants/day per IP (${perClient.ipRangeGrantsPerDay} per IP range)"
            } else {
                "3 grants/day per IP"
            }
        Text(
            text = "Per-IP caps: $caps · Cooldown: ${Formatters.formatCountdown(faucet.cooldownSeconds * 1_000)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (faucet.pendingGrants > 0) {
            Text(
                text = "${faucet.pendingGrants} grant(s) pending on the faucet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Shimmering placeholder list shown while the wallet store loads. */
@Composable
private fun WalletListSkeleton() {
    val transition = rememberInfiniteTransition(label = "wallet-skeleton")
    val alpha by
        transition.animateFloat(
            initialValue = 0.38f,
            targetValue = 0.12f,
            animationSpec =
                infiniteRepeatable(
                    animation = tween(durationMillis = 700),
                    repeatMode = RepeatMode.Reverse,
                ),
            label = "wallet-skeleton-alpha",
        )
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SkeletonBlock(
            modifier =
                Modifier
                    .fillMaxWidth(0.35f)
                    .height(28.dp),
            alpha = alpha,
        )
        repeat(6) {
            SkeletonBlock(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(84.dp),
                alpha = alpha,
            )
        }
    }
}

@Composable
private fun SkeletonBlock(
    modifier: Modifier,
    alpha: Float,
) {
    Box(
        modifier =
            modifier
                .alpha(alpha)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp)),
    )
}

/** One-second wall-clock ticker for the countdown chips (UI-only, no VM clock). */
@Composable
private fun rememberNowEpochMs(): State<Long> =
    produceState(initialValue = Formatters.epochOfNow()) {
        while (true) {
            delay(1_000)
            value = Formatters.epochOfNow()
        }
    }

/**
 * Serializes the address book (addresses + names only, never secrets) and copies
 * it to the clipboard — no share sheet, the app never hands data to external
 * apps. Returns true when the JSON landed on the clipboard.
 */
private suspend fun copyAddressBook(
    context: android.content.Context,
    accounts: List<WalletAccount>,
): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            val book = Json.encodeToString(ListSerializer(WalletAccount.serializer()), accounts)
            copyToClipboard(context, book)
        }.getOrDefault(false)
    }
