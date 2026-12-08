package com.secretarrow.flgo.feature.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlOutlinedButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.SectionHeader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Encrypted multi-wallet backup (Settings → Security).
 *
 * The backup bytes are produced and consumed by [android.app.Application]-side
 * code (`BackupExporter` v2: AES-256-GCM over every wallet + seed phrase under
 * a PBKDF2-derived key). This screen only orchestrates user intent:
 *
 * - **Export** — the SAF `CreateDocument` picker hands back a URI the user
 *   controls; the payload is streamed to it through `contentResolver`. No
 *   storage permission is ever requested; the file can live anywhere the
 *   picker can write (Downloads, Drive, USB OTG...).
 * - **Import** — the SAF `OpenDocument` picker hands back a readable URI; the
 *   bytes are streamed back, validated and restored wallet by wallet.
 *
 * Every failure surfaces as an inline banner with a typed message — no
 * snackbars, no toasts, no crashes on unreadable or oversized files.
 */
@Composable
internal fun BackupSection(
    viewModel: SettingsViewModel,
    state: SettingsViewModel.UiState,
) {
    var passphrase by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
            uri?.let { target ->
                viewModel.exportBackup(passphrase) { bytes -> writeToUri(context, target, bytes) }
            }
        }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { source ->
                viewModel.importBackup({ readFromUri(context, source) }, passphrase)
            }
        }

    SectionHeader(
        title = "Encrypted backup",
        subtitle = "One encrypted file with every wallet and its seed phrase",
    )
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            "Backups include every wallet name, address and recovery phrase, sealed with " +
                "AES-256-GCM under the passphrase you choose below. Anyone holding BOTH the " +
                "file and the passphrase can restore every wallet — store them separately. " +
                "Losing the passphrase means the backup can never be opened again.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "${state.walletCount} wallet(s) stored — all of them are included.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        BackupPassphraseFields(
            passphrase = passphrase,
            confirm = confirm,
            onPassphraseChange = { passphrase = it },
            onConfirmChange = { confirm = it },
        )
        if (state.backupBusy) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FlButton(
                text = "Export backup",
                onClick = { exportLauncher.launch(backupFileName()) },
                enabled = !state.backupBusy && passphrase.length >= SettingsViewModel.MIN_BACKUP_PASSPHRASE_LENGTH && passphrase == confirm,
            )
            FlOutlinedButton(
                text = "Import backup",
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                enabled = !state.backupBusy && passphrase.length >= SettingsViewModel.MIN_BACKUP_PASSPHRASE_LENGTH,
            )
        }
        state.backupResult?.let { result ->
            Spacer(Modifier.height(4.dp))
            InlineBanner(
                text = result.message,
                severity = if (result.ok) BannerSeverity.Success else BannerSeverity.Error,
                action = { FlTextButton("Dismiss", onClick = viewModel::clearBackupResult) },
            )
        }
    }
}

/** Passphrase entry fields (with confirm) used for both export and import. */
@Composable
private fun BackupPassphraseFields(
    passphrase: String,
    confirm: String,
    onPassphraseChange: (String) -> Unit,
    onConfirmChange: (String) -> Unit,
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    val transformation =
        if (visible) VisualTransformation.None else PasswordVisualTransformation()
    OutlinedTextField(
        value = passphrase,
        onValueChange = onPassphraseChange,
        label = { Text("Backup passphrase") },
        singleLine = true,
        visualTransformation = transformation,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (visible) "Hide passphrase" else "Show passphrase",
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(4.dp))
    OutlinedTextField(
        value = confirm,
        onValueChange = onConfirmChange,
        label = { Text("Confirm passphrase (export)") },
        singleLine = true,
        visualTransformation = transformation,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        isError = confirm.isNotEmpty() && confirm != passphrase,
        modifier = Modifier.fillMaxWidth(),
    )
    if (confirm.isNotEmpty() && confirm != passphrase) {
        Text(
            "The passphrases do not match yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Timestamped backup file name, e.g. fl-go-backup-20261208-0941.flbk. */
internal fun backupFileName(): String = "fl-go-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".flbk"

/** MIME type used when creating a new backup document. */
private const val BACKUP_MIME = "application/octet-stream"

/** Safety cap for import payloads (a 1000-wallet backup stays well below this). */
internal const val MAX_BACKUP_BYTES = 64 * 1024 * 1024

/**
 * Streams [bytes] into the SAF [uri]. Returns an error message on failure or
 * null when the write succeeded; never throws, never leaks stack traces to
 * the user.
 */
internal fun writeToUri(
    context: Context,
    uri: Uri,
    bytes: ByteArray,
): String? =
    runCatching {
        val stream =
            context.contentResolver.openOutputStream(uri, "wt")
                ?: return@runCatching "Could not open the destination file"
        stream.use { it.write(bytes) }
        null
    }.getOrElse { "Could not write the backup file: ${it.message ?: "unknown error"}" }

/**
 * Streams the payload behind [uri] back into memory (capped at
 * [MAX_BACKUP_BYTES]). Returns null when the file is missing, unreadable or
 * oversized — the caller reports a typed inline error instead of crashing.
 */
internal fun readFromUri(
    context: Context,
    uri: Uri,
): ByteArray? =
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                total += read
                if (total > MAX_BACKUP_BYTES) return@runCatching null
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        }
    }.getOrNull()
