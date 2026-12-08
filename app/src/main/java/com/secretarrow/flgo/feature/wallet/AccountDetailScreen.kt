package com.secretarrow.flgo.feature.wallet

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.designsystem.AddressChip
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.EmptyState
import com.secretarrow.flgo.core.designsystem.ErrorState
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlOutlinedButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.LoadingState
import com.secretarrow.flgo.core.designsystem.MonoFamily
import com.secretarrow.flgo.core.designsystem.QrCode
import com.secretarrow.flgo.core.designsystem.SecureReveal
import com.secretarrow.flgo.core.designsystem.SectionHeader
import com.secretarrow.flgo.core.designsystem.StatCard
import com.secretarrow.flgo.core.util.BackupExporter
import com.secretarrow.flgo.core.util.Formatters
import com.secretarrow.flgo.core.util.copyToClipboard
import com.secretarrow.flgo.nav.Nav
import kotlinx.coroutines.delay

private const val EXPLORER_URL = "https://testnet.flopscan.io"

/** Explorer page of one account. */
private fun explorerAccountUrl(address: String): String = "$EXPLORER_URL/account/$address"

/**
 * Account detail: identity + QR, balance stats, hold-to-reveal recovery phrase
 * and an inline (never-dialog) delete confirmation.
 */
@Composable
fun AccountDetailScreen(
    nav: Nav,
    accountId: String,
) {
    val viewModel: AccountDetailViewModel = hiltViewModel()
    LaunchedEffect(accountId) { viewModel.setAccountId(accountId) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    when (val s = state) {
        AccountDetailUiState.Loading -> LoadingState(label = "Loading account…")
        is AccountDetailUiState.Error -> ErrorState(message = s.message, onRetry = viewModel::retry)
        AccountDetailUiState.NotFound ->
            EmptyState(
                title = "Account not found",
                body = "This wallet is not on this device anymore. Create a new one or import your recovery phrase.",
                action = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlButton(text = "Create wallet", onClick = { nav.openCreateWallet() })
                        FlTextButton(text = "Import wallet", onClick = { nav.openImportWallet() })
                    }
                },
            )
        is AccountDetailUiState.Content ->
            AccountDetailContent(
                state = s,
                nav = nav,
                viewModel = viewModel,
            )
    }
}

@Composable
private fun AccountDetailContent(
    state: AccountDetailUiState.Content,
    nav: Nav,
    viewModel: AccountDetailViewModel,
) {
    val context = LocalContext.current
    val account = state.account
    val nowMs by rememberNowEpochMs()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = account.name,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            if (state.isActive) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        text = "Active",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
        if (!state.isActive) {
            FlOutlinedButton(text = "Set as active wallet", onClick = viewModel::setActive)
        }
        if (copied) {
            InlineBanner(text = "Address copied to clipboard.", severity = BannerSeverity.Success)
        }
        val error = state.error
        if (error != null) {
            InlineBanner(text = error, severity = BannerSeverity.Error)
        }

        // Identity + QR
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = account.address,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AddressChip(
                    address = account.address,
                    onCopy = { address ->
                        copied = true
                        copyToClipboard(context, address)
                    },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlTextButton(text = "Copy address", onClick = {
                    copied = true
                    copyToClipboard(context, account.address)
                })
                FlTextButton(text = "View on explorer", onClick = { nav.openExternal(explorerAccountUrl(account.address)) })
            }
            PublicKeyRow(publicKeyHex = account.publicKeyHex, onCopy = {
                copied = true
                copyToClipboard(context, account.publicKeyHex)
            })
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QrCode(data = account.address, sizeDp = 180)
            }
        }

        // Balance stats
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                label = "Free FLOP",
                value = Formatters.formatFlop(account.balance?.freeFlop ?: "0"),
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = "Reserved FLOP",
                value = Formatters.formatFlop(account.balance?.reservedFlop ?: "0"),
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = "Nonce",
                value = (account.balance?.nonce ?: 0L).toString(),
                modifier = Modifier.weight(1f),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.refreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.height(20.dp),
                    strokeWidth = 2.dp,
                )
            }
            FlOutlinedButton(
                text = "Refresh balance",
                onClick = viewModel::refreshBalance,
                enabled = !state.refreshing,
                modifier = Modifier.weight(1f),
            )
        }

        // Faucet claim state + history for this wallet
        FaucetClaimStateCard(claimState = account.claimState, nowMs = nowMs)
        ClaimsHistoryCard(claims = state.claims, onOpenExplorer = { url -> nav.openExternal(url) })

        // Per-account DID identity (ed25519 did:key, encrypted like the seed)
        DidIdentityCard(
            state = state,
            onLoadDid = viewModel::loadDid,
            onSign = viewModel::signWithDid,
        )

        // Wallet activity (offline log from balance polling + in-app events)
        WalletActivityCard(
            activity = state.activity,
            explorerUrl = explorerAccountUrl(account.address),
            onOpenExternal = { url -> nav.openExternal(url) },
        )

        // Recovery phrase (hold to reveal)
        SectionHeader(title = "Recovery phrase", subtitle = "Encrypted on this device")
        InlineBanner(
            text =
                "Never share your recovery phrase. The FLOP team will never ask for it. " +
                    "Anyone holding it controls your wallet.",
            severity = BannerSeverity.Warning,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                viewModel.onSeedHoldStarted()
                                try {
                                    awaitRelease()
                                } finally {
                                    viewModel.onSeedHoldEnded()
                                }
                            },
                        )
                    },
        ) {
            val seed = state.seed
            if (state.seedVisible && seed != null) {
                // The phrase only exists in memory while held; SecureReveal adds its
                // own gate (biometric / hold) in front of the plaintext.
                SecureReveal(
                    revealLabel = "Hold to reveal recovery phrase",
                    secretContent = {
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant,
                                        RoundedCornerShape(16.dp),
                                    ).border(
                                        1.dp,
                                        MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(16.dp),
                                    ).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = seed,
                                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = MonoFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            FlTextButton(
                                text = "Copy phrase",
                                onClick = {
                                    copied = true
                                    copyToClipboard(context, seed)
                                },
                            )
                        }
                    },
                )
            } else {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Hold to reveal recovery phrase",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Keep holding while you read it — it hides when you let go.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Encrypted backup export (share sheet)
        BackupExportCard(
            onRequestBackup = { passphrase ->
                viewModel.exportBackup(passphrase) { phrase, pw ->
                    BackupExporter.shareEncryptedBackup(context, account.name, phrase, pw)
                }
            },
        )

        // Delete (inline confirmation card, never a dialog)
        DeleteAccountCard(
            accountName = account.name,
            confirming = state.confirmDelete,
            onRequest = viewModel::requestDelete,
            onCancel = viewModel::cancelDelete,
            onConfirm = viewModel::delete,
        )
    }
}

/** Claim-state card: countdown to eligibility, lifetime granted, refill estimate. */
@Composable
private fun FaucetClaimStateCard(
    claimState: FaucetClaimState?,
    nowMs: Long,
) {
    SectionHeader(title = "Faucet", subtitle = "Claim state for this wallet")
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (claimState == null) {
            InlineBanner(
                text = "No faucet claims recorded for this wallet yet.",
                severity = BannerSeverity.Info,
            )
            return@Column
        }
        val remaining = (claimState.nextEligibleAtEpochMs ?: 0L) - nowMs
        val ready = remaining <= 0L
        Text(
            text =
                if (ready) {
                    "Ready to claim — eligible now"
                } else {
                    "Next eligibility in ${Formatters.formatCountdown(remaining)}"
                },
            style = MaterialTheme.typography.titleSmall,
            color = if (ready) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Lifetime granted",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${claimState.lifetimeGrantedFlop} FLOP",
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = MonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Claims",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${claimState.claimCount}",
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = MonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        // Honest, local estimate — the faucet makes the final call.
        Text(
            text =
                when (claimState.refillEligible) {
                    true -> "spend detected — refill pool"
                    false -> "no spend detected yet — starter rules apply"
                    null -> "spend detection pending"
                },
            style = MaterialTheme.typography.labelMedium,
            color =
                if (claimState.refillEligible == true) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier =
                Modifier
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(8.dp),
                    ).padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/** Faucet claim history: typed outcome chips with amount, reason and time. */
@Composable
private fun ClaimsHistoryCard(
    claims: List<ClaimRecord>,
    onOpenExplorer: (String) -> Unit,
) {
    if (claims.isEmpty()) return
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Claim history",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        claims.take(10).forEach { record ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ClaimOutcomeChip(kind = record.kind)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val amount = record.amountFlop
                    val detail =
                        when {
                            amount != null -> "Granted $amount FLOP"
                            record.reason != null -> "Refused (${record.reason})"
                            else -> record.kind.name
                        }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = Formatters.formatRelativeTime(record.requestedAtEpochMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (record.txHash != null) {
                FlTextButton(
                    text = "View grant on explorer",
                    onClick = { onOpenExplorer(explorerAccountUrl(record.address)) },
                )
            }
        }
    }
}

@Composable
private fun ClaimOutcomeChip(kind: ClaimOutcomeKind) {
    val (label, color) =
        when (kind) {
            ClaimOutcomeKind.Granted -> "Granted" to MaterialTheme.colorScheme.tertiary
            ClaimOutcomeKind.Refused -> "Refused" to MaterialTheme.colorScheme.error
            ClaimOutcomeKind.Unknown -> "Unknown" to MaterialTheme.colorScheme.primary
            ClaimOutcomeKind.RequiresWeb -> "RequiresWeb" to MaterialTheme.colorScheme.primary
        }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .background(color.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** One-second wall-clock ticker for the countdowns (UI-only, no VM clock). */
@Composable
private fun rememberNowEpochMs(): State<Long> =
    produceState(initialValue = Formatters.epochOfNow()) {
        while (true) {
            delay(1_000)
            value = Formatters.epochOfNow()
        }
    }

/** Truncated public key with a copy affordance. */
@Composable
private fun PublicKeyRow(
    publicKeyHex: String,
    onCopy: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Public key",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = publicKeyHex.take(16) + "…" + publicKeyHex.takeLast(8),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        FlTextButton(text = "Copy", onClick = onCopy)
    }
}

/**
 * Encrypted backup export: the user types a passphrase, the app seals the
 * recovery phrase with AES-256-GCM (key derived via PBKDF2) and hands the
 * file to the system share sheet. The passphrase never leaves the device.
 */
@Composable
private fun BackupExportCard(onRequestBackup: (CharArray) -> Unit) {
    SectionHeader(title = "Encrypted backup", subtitle = "Export this wallet safely")
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text =
                "Exports the recovery phrase encrypted with your passphrase (AES-256-GCM, " +
                    "PBKDF2 210k iterations). A leaked backup file alone reveals nothing without the passphrase. " +
                    "The FLOP team can never recover a lost passphrase.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = passphrase,
            onValueChange = {
                passphrase = it
                mismatch = false
            },
            label = { Text("Backup passphrase") },
            visualTransformation =
                androidx.compose.ui.text.input
                    .PasswordVisualTransformation(),
            singleLine = true,
            isError = mismatch,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = confirm,
            onValueChange = {
                confirm = it
                mismatch = false
            },
            label = { Text("Repeat passphrase") },
            visualTransformation =
                androidx.compose.ui.text.input
                    .PasswordVisualTransformation(),
            singleLine = true,
            isError = mismatch,
            supportingText =
                if (mismatch) {
                    { Text("Passphrases do not match") }
                } else {
                    null
                },
            modifier = Modifier.fillMaxWidth(),
        )
        if (mismatch) {
            InlineBanner(
                text = "The two passphrases do not match. Re-enter them and try again.",
                severity = BannerSeverity.Error,
            )
        }
        Button(
            onClick = {
                if (passphrase.length >= 8 && passphrase == confirm) {
                    onRequestBackup(passphrase.toCharArray())
                } else {
                    mismatch = true
                }
            },
            enabled = passphrase.isNotEmpty() && confirm.isNotEmpty(),
            colors = ButtonDefaults.buttonColors(),
        ) {
            Text("Create encrypted backup")
        }
    }
}

/** Inline (never-dialog) delete confirmation card. */
@Composable
private fun DeleteAccountCard(
    accountName: String,
    confirming: Boolean,
    onRequest: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    SectionHeader(title = "Danger zone", subtitle = "Removes the wallet from this device")
    if (!confirming) {
        FlTextButton(text = "Delete account", onClick = onRequest)
        return
    }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(16.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text =
                "Delete \"$accountName\" from this device? On-chain funds stay on the " +
                    "network, but you can only access them again with the recovery phrase.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCancel) {
                Text(text = "Cancel")
            }
            OutlinedButton(
                onClick = onConfirm,
                colors =
                    ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
            ) {
                Text(text = "Delete permanently")
            }
        }
    }
}

/** Per-account DID identity card: load, sign a message, copy signature / signed URL. */
@Composable
private fun DidIdentityCard(
    state: AccountDetailUiState.Content,
    onLoadDid: () -> Unit,
    onSign: (String) -> Unit,
) {
    val context = LocalContext.current
    val did = state.did
    if (did == null) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text =
                    "Each wallet owns an Ed25519 did:key identity for signing " +
                        "community-chat messages. The secret stays encrypted in the vault " +
                        "and is never shared.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.didBusy) {
                    CircularProgressIndicator(modifier = Modifier.height(20.dp), strokeWidth = 2.dp)
                }
                FlOutlinedButton(
                    text = "Load DID identity",
                    onClick = onLoadDid,
                    enabled = !state.didBusy,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        return
    }
    var didMessage by remember { mutableStateOf("") }
    var didCopied by remember { mutableStateOf(false) }
    LaunchedEffect(didCopied) {
        if (didCopied) {
            delay(2_000)
            didCopied = false
        }
    }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = did.did,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlTextButton(text = "Copy DID", onClick = {
            didCopied = true
            copyToClipboard(context, did.did)
        })
        OutlinedTextField(
            value = didMessage,
            onValueChange = { didMessage = it },
            label = { Text("Message to sign") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        FlOutlinedButton(
            text = "Sign message",
            onClick = { onSign(didMessage) },
            enabled = !state.didBusy && didMessage.isNotBlank(),
        )
        val signature = state.didSignature
        if (signature != null) {
            Text(
                text = "Ed25519 signature",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = signature,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlTextButton(text = "Copy signature", onClick = {
                didCopied = true
                copyToClipboard(context, signature)
            })
            val url = state.didUrl
            if (url != null) {
                Text(
                    text = "Signed say-URL (technocore lane)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlTextButton(text = "Copy signed URL", onClick = {
                    didCopied = true
                    copyToClipboard(context, url)
                })
            }
        }
        if (didCopied) {
            InlineBanner(text = "Copied to clipboard.", severity = BannerSeverity.Success)
        }
    }
}

/** Offline wallet activity log card fed by balance polling and in-app events. */
@Composable
private fun WalletActivityCard(
    activity: List<com.secretarrow.flgo.core.data.db.ActivityEventEntity>,
    explorerUrl: String,
    onOpenExternal: (String) -> Unit,
) {
    SectionHeader(title = "Activity", subtitle = "Detected on-chain changes and in-app events")
    if (activity.isEmpty()) {
        InlineBanner(
            text = "No activity recorded yet. Balance polling logs nonce and balance changes here.",
            severity = BannerSeverity.Info,
        )
        return
    }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        activity.take(8).forEach { event ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = event.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = Formatters.formatRelativeTime(event.occurredAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FlTextButton(
            text = "Open full history on the explorer",
            onClick = { onOpenExternal(explorerUrl) },
        )
    }
}
