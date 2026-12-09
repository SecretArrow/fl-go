package com.secretarrow.flgo.feature.wallet

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.MonoFamily
import com.secretarrow.flgo.core.util.Formatters

/** Per-row wallet actions, grouped so WalletRow stays within the parameter budget. */
internal data class WalletRowActions(
    val onSwitchActive: () -> Unit,
    val onOpenDetails: () -> Unit,
    val onRequestRename: () -> Unit,
    val onRenameSave: (String) -> Unit,
    val onRenameCancel: () -> Unit,
    val onRequestDelete: () -> Unit,
    val onDeleteConfirm: () -> Unit,
    val onDeleteCancel: () -> Unit,
)

/** One searchable wallet row with overflow menu, inline rename and delete confirm. */
@Composable
internal fun WalletRow(
    account: WalletAccount,
    isActive: Boolean,
    renaming: Boolean,
    confirmingDelete: Boolean,
    actions: WalletRowActions,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var draft by remember(account.id) { mutableStateOf(account.name) }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .animateContentSize()
                .background(
                    MaterialTheme.colorScheme.surface,
                    RoundedCornerShape(18.dp),
                ).border(
                    1.dp,
                    if (isActive) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    RoundedCornerShape(18.dp),
                ).let { modifier ->
                    if (isActive || renaming || confirmingDelete) {
                        modifier
                    } else {
                        modifier.clickable(onClick = actions.onSwitchActive)
                    }
                }.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = account.name,
                        style = MaterialTheme.typography.titleMedium,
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
                Text(
                    text = "${Formatters.formatFlop(account.balance?.freeFlop ?: "0")} FLOP",
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = MonoFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Wallet actions",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(text = "Rename") },
                        onClick = {
                            menuOpen = false
                            actions.onRequestRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = "View details") },
                        onClick = {
                            menuOpen = false
                            actions.onOpenDetails()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = "Delete") },
                        onClick = {
                            menuOpen = false
                            actions.onRequestDelete()
                        },
                    )
                }
            }
        }
        AnimatedVisibility(visible = renaming) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    label = { Text(text = "Wallet name") },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("rename_field_${account.id}"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlButton(
                        text = "Save",
                        onClick = { actions.onRenameSave(draft) },
                        enabled = draft.isNotBlank(),
                    )
                    FlTextButton(text = "Cancel", onClick = actions.onRenameCancel)
                }
            }
        }
        AnimatedVisibility(visible = confirmingDelete) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text =
                        "Delete \"${account.name}\" from this device? On-chain funds stay on the network — " +
                            "only the recovery phrase can restore them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = actions.onDeleteCancel) {
                        Text(text = "Cancel")
                    }
                    OutlinedButton(
                        onClick = actions.onDeleteConfirm,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Text(text = "Delete permanently")
                    }
                }
            }
        }
    }
}

/** Shared "ACTIVE" pill used by the wallet rows and the switcher picker. */
@Composable
internal fun ActiveBadge() {
    Text(
        text = "ACTIVE",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.tertiary,
        modifier =
            Modifier
                .background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
