package com.secretarrow.flgo.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.secretarrow.flgo.BuildConfig
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiProviderType
import com.secretarrow.flgo.core.data.model.NotificationPrefs
import com.secretarrow.flgo.core.data.model.ThemeMode
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlOutlinedButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.SectionHeader
import com.secretarrow.flgo.nav.Nav
import java.util.UUID

/** App settings: AI providers, notifications, security and about. */
@Composable
fun SettingsScreen(nav: Nav) {
    val viewModel: SettingsViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var formVisible by remember { mutableStateOf(false) }
    var editingConfig by remember { mutableStateOf<AiProviderConfig?>(null) }
    val notifPermission = rememberNotificationPermissionGate()

    // imePadding BEFORE verticalScroll so focused fields stay above the keyboard.
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState()),
    ) {
        Text(
            "Settings",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
        state.error?.let {
            InlineBanner(
                text = it,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                severity = BannerSeverity.Error,
                action = { FlTextButton("Dismiss", onClick = viewModel::clearError) },
            )
        }

        ThemeSection(selected = state.settings.themeMode, onSelect = viewModel::setThemeMode)

        SectionHeader(
            title = "AI providers",
            subtitle = "OpenAI-compatible endpoints; the active one powers FL Assistant",
            trailing = {
                if (!formVisible) {
                    FlTextButton(
                        "Add provider",
                        onClick = {
                            editingConfig = null
                            formVisible = true
                        },
                    )
                }
            },
        )
        state.testResult?.let { result ->
            InlineBanner(
                text = result.message,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                severity = if (result.ok) BannerSeverity.Success else BannerSeverity.Error,
            )
        }
        state.providers.forEach { provider ->
            ProviderCard(
                provider = provider,
                isActive = provider.config.id == state.activeConfigId,
                onSetActive = { viewModel.setActiveProvider(provider.config.id) },
                onEdit = {
                    editingConfig = provider.config
                    formVisible = true
                },
                onTest = { viewModel.testProvider(provider.config) },
                onDelete = { viewModel.deleteProvider(provider.config.id) },
            )
        }
        if (state.providers.isEmpty() && !formVisible) {
            Text(
                "No providers yet. Add OpenRouter, NVIDIA NIM or a custom OpenAI-compatible endpoint.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (formVisible) {
            ProviderForm(
                initial = editingConfig,
                testing = state.testing,
                onSave = { config ->
                    viewModel.saveProvider(config)
                    formVisible = false
                    editingConfig = null
                },
                onTest = viewModel::testProvider,
                onCancel = {
                    formVisible = false
                    editingConfig = null
                },
            )
        }

        NotificationsSection(
            viewModel = viewModel,
            notifications = state.settings.notifications,
            permissionGate = notifPermission,
        )

        SectionHeader(title = "Network", subtitle = "Substrate JSON-RPC endpoint")
        NetworkRpcCard(
            current = state.settings.customRpcUrl.orEmpty(),
            onSave = viewModel::setCustomRpcUrl,
        )

        SectionHeader(title = "Security", subtitle = "Protect the app and your seed phrase")
        ToggleRow(
            title = "App lock",
            subtitle = "Requires your device screen lock or biometrics where available",
            checked = state.settings.appLockEnabled,
            onCheckedChange = viewModel::setAppLock,
        )
        BackupSection(viewModel = viewModel, state = state)

        SectionHeader(title = "About", subtitle = "FL Toolkit for FLOP testnet")
        AboutCard(nav = nav)
    }
}

/** Theme mode switcher: system / dark / light. */
@Composable
private fun ThemeSection(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
) {
    SectionHeader(title = "Theme", subtitle = "Dark is the FL default; System follows your device")
    SingleChoiceSegmentedButtonRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
    ) {
        listOf(
            ThemeMode.System to "System",
            ThemeMode.Dark to "Dark",
            ThemeMode.Light to "Light",
        ).forEachIndexed { index, (mode, label) ->
            SegmentedButton(
                selected = selected == mode,
                onClick = { onSelect(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = 3),
                label = { Text(text = label) },
            )
        }
    }
}

/** Notification toggles, reminder timing, quiet hours and cadence. */
@Composable
private fun NotificationsSection(
    viewModel: SettingsViewModel,
    notifications: NotificationPrefs,
    permissionGate: NotificationPermissionGate,
) {
    SectionHeader(title = "Notifications", subtitle = "Daily airdrop reminders and network alerts")
    if (!permissionGate.granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val context = LocalContext.current
        InlineBanner(
            text =
                if (permissionGate.deniedNote) {
                    "Notification permission was denied. Enable it in system settings to receive reminders."
                } else {
                    "Notification permission is required for reminders."
                },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            severity = BannerSeverity.Warning,
            action = { FlTextButton("Open system settings", onClick = { openAppSystemSettings(context) }) },
        )
    }
    ToggleRow(
        title = "Daily airdrop reminder",
        subtitle = "Reminds you to complete the day's testnet tasks",
        checked = notifications.dailyReminderEnabled,
        onCheckedChange = { enabled ->
            if (enabled) {
                permissionGate.require { viewModel.setDailyReminder(true) }
            } else {
                viewModel.setDailyReminder(false)
            }
        },
    )
    if (notifications.dailyReminderEnabled) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                "Reminder time: %02d:%02d".format(notifications.reminderHour, notifications.reminderMinute),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "Hour",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = notifications.reminderHour.toFloat(),
                onValueChange = { viewModel.setReminderTime(it.toInt(), notifications.reminderMinute) },
                valueRange = 0f..23f,
                steps = 22,
            )
            Text(
                "Minute",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = notifications.reminderMinute.toFloat(),
                onValueChange = { viewModel.setReminderTime(notifications.reminderHour, it.toInt()) },
                valueRange = 0f..59f,
                steps = 58,
            )
        }
    }
    ToggleRow(
        title = "Faucet reminders",
        subtitle = "Alerts when the testnet faucet is ready to claim",
        checked = notifications.faucetReminderEnabled,
        onCheckedChange = { enabled ->
            if (enabled) {
                permissionGate.require { viewModel.setFaucetReminder(true) }
            } else {
                viewModel.setFaucetReminder(false)
            }
        },
    )
    ToggleRow(
        title = "Snapshot alerts",
        subtitle = "Warns as genesis snapshot dates approach",
        checked = notifications.snapshotAlertsEnabled,
        onCheckedChange = { enabled ->
            if (enabled) {
                permissionGate.require { viewModel.setSnapshotAlerts(true) }
            } else {
                viewModel.setSnapshotAlerts(false)
            }
        },
    )
    ToggleRow(
        title = "AI opportunity alerts",
        subtitle = "A background agent suggests the next best participation action",
        checked = notifications.aiAlertsEnabled,
        onCheckedChange = { enabled ->
            if (enabled) {
                permissionGate.require { viewModel.setAiAlerts(true) }
            } else {
                viewModel.setAiAlerts(false)
            }
        },
    )
    ToggleRow(
        title = "Faucet ready alerts",
        subtitle = "Fires when the active wallet can claim again",
        checked = notifications.faucetReadyAlerts,
        onCheckedChange = { enabled ->
            if (enabled) {
                permissionGate.require { viewModel.setFaucetReadyAlerts(true) }
            } else {
                viewModel.setFaucetReadyAlerts(false)
            }
        },
    )
    ToggleRow(
        title = "Announcement alerts",
        subtitle = "Docs changes, releases and faucet pool events",
        checked = notifications.announcementAlerts,
        onCheckedChange = { enabled ->
            if (enabled) {
                permissionGate.require { viewModel.setAnnouncementAlerts(true) }
            } else {
                viewModel.setAnnouncementAlerts(false)
            }
        },
    )
    ToggleRow(
        title = "Auto-claim faucet grants",
        subtitle = "The app claims for the active wallet when eligible",
        checked = notifications.autoClaimEnabled,
        onCheckedChange = viewModel::setAutoClaim,
    )
    if (notifications.autoClaimEnabled) {
        InlineBanner(
            text =
                "The app will claim for the ACTIVE wallet when eligible. Never for " +
                    "captcha-gated pools. Respects quiet hours and daily IP caps.",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            severity = BannerSeverity.Warning,
        )
    }
    ToggleRow(
        title = "Quiet hours",
        subtitle = "No notifications during the quiet window; jobs still run",
        checked = notifications.quietHoursEnabled,
        onCheckedChange = viewModel::setQuietHours,
    )
    if (notifications.quietHoursEnabled) {
        QuietHoursCard(prefs = notifications, onChange = viewModel::setQuietWindow)
    }
    ReminderFrequencyCard(
        selectedHours = notifications.reminderFrequencyHours,
        onSelect = viewModel::setReminderFrequency,
    )
}

/** Visible state of the notification-permission gate. */
private data class NotificationPermissionGate(
    val granted: Boolean,
    val deniedNote: Boolean,
    val require: (() -> Unit) -> Unit,
)

/** Notification permission gate: grant state, denial note and a guarded request runner. */
@Composable
private fun rememberNotificationPermissionGate(): NotificationPermissionGate {
    val context = LocalContext.current
    var notifGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var notifDeniedNote by remember { mutableStateOf(false) }
    var pendingNotifAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    // Re-check the OS grant state on every resume: the user can grant (or
    // revoke) the permission in the system settings page and come back, and
    // the remembered state must follow the system, not stay frozen.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val granted = hasNotificationPermission(context)
                    notifGranted = granted
                    if (granted) notifDeniedNote = false
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val permissionLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            notifGranted = granted
            if (granted) {
                pendingNotifAction?.invoke()
                notifDeniedNote = false
            } else {
                notifDeniedNote = true
            }
            pendingNotifAction = null
        }
    val require: (() -> Unit) -> Unit = { action ->
        if (notifGranted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            action()
        } else {
            pendingNotifAction = action
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    return NotificationPermissionGate(granted = notifGranted, deniedNote = notifDeniedNote, require = require)
}

/** About card: version, disclaimer and official links. */
@Composable
private fun AboutCard(nav: Nav) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "FL Toolkit is an independent community helper for the FLOP Network testnet genesis " +
                "airdrop. It is not an official FLOP Labs product. FLOP has no token and no monetary " +
                "value; never share your seed phrase with anyone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        FlTextButton("Official links (flop.finance)", onClick = { nav.openExternal("https://flop.finance/official") })
        FlTextButton("Docs (docs.flop.network)", onClick = { nav.openExternal("https://docs.flop.network") })
        FlTextButton("X @flop_labs", onClick = { nav.openExternal("https://x.com/flop_labs") })
        FlTextButton("Explorer (testnet.flopscan.io)", onClick = { nav.openExternal("https://testnet.flopscan.io") })
    }
}

/** Reminder cadence chips (faucet / balance reminder frequency). */
@Composable
private fun ReminderFrequencyCard(
    selectedHours: Int,
    onSelect: (Int) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            "Reminder frequency",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "How often periodic reminders (faucet, balance) may reach you",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(6, 12, 24, 48).forEach { hours ->
                FilterChip(
                    selected = selectedHours == hours,
                    onClick = { onSelect(hours) },
                    label = { Text("${hours}h") },
                )
            }
        }
    }
}

/** Custom RPC endpoint card: empty = verified default endpoint. */
@Composable
private fun NetworkRpcCard(
    current: String,
    onSave: (String) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        var rpcDraft by remember(current) { mutableStateOf(current) }
        Text(
            "Leave empty to use the verified default (testnet.flop.network). " +
                "A custom endpoint must serve the same FLOP Testnet chain.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = rpcDraft,
            onValueChange = { rpcDraft = it },
            label = { Text("Custom RPC URL (https)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        FlOutlinedButton(
            text = "Save RPC endpoint",
            onClick = { onSave(rpcDraft) },
        )
    }
}

/** Quiet-hours window sliders (start / end hour). */
@Composable
private fun QuietHoursCard(
    prefs: NotificationPrefs,
    onChange: (Int, Int) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            "Quiet window: %02d:00 – %02d:00".format(prefs.quietStartHour, prefs.quietEndHour),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "Start hour",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = prefs.quietStartHour.toFloat(),
            onValueChange = { onChange(it.toInt(), prefs.quietEndHour) },
            valueRange = 0f..23f,
            steps = 22,
        )
        Text(
            "End hour",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = prefs.quietEndHour.toFloat(),
            onValueChange = { onChange(prefs.quietStartHour, it.toInt()) },
            valueRange = 0f..23f,
            steps = 22,
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ProviderCard(
    provider: SettingsViewModel.ProviderCardUi,
    isActive: Boolean,
    onSetActive: () -> Unit,
    onEdit: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                .border(
                    1.dp,
                    if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(16.dp),
                ).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                provider.config.type.label(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Text(
                provider.config.model,
                style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            provider.maskedKey,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            provider.config.displayBaseUrl,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = isActive, onClick = onSetActive)
            Text("Set active", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FlTextButton("Test", onClick = onTest)
            FlTextButton("Edit", onClick = onEdit)
            FlTextButton("Delete", onClick = onDelete)
        }
    }
}

@Composable
private fun ProviderForm(
    initial: AiProviderConfig?,
    testing: Boolean,
    onSave: (AiProviderConfig) -> Unit,
    onTest: (AiProviderConfig) -> Unit,
    onCancel: () -> Unit,
) {
    var type by remember(initial?.id) { mutableStateOf(initial?.type ?: AiProviderType.OpenRouter) }
    var baseUrl by remember(initial?.id) {
        mutableStateOf(initial?.baseUrl.takeUnless { it.isNullOrBlank() } ?: "https://openrouter.ai/api/v1")
    }
    var apiKey by remember(initial?.id) { mutableStateOf(initial?.apiKey ?: "") }
    var model by remember(initial?.id) { mutableStateOf(initial?.model ?: "") }
    var temperature by remember(initial?.id) { mutableStateOf((initial?.temperature ?: 0.4).toFloat()) }
    var maxTokensText by remember(initial?.id) { mutableStateOf((initial?.maxTokens ?: 2048L).toString()) }
    var keyVisible by remember(initial?.id) { mutableStateOf(false) }

    fun buildConfig() =
        AiProviderConfig(
            id = initial?.id ?: UUID.randomUUID().toString(),
            type = type,
            baseUrl = if (type == AiProviderType.Custom) baseUrl.trim() else defaultBaseUrl(type),
            apiKey = apiKey.trim(),
            model = model.trim(),
            temperature = temperature.toDouble(),
            maxTokens = maxTokensText.toLongOrNull() ?: 2048L,
        )

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                .padding(12.dp),
    ) {
        Text(
            if (initial == null) "Add provider" else "Edit provider",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AiProviderType.entries.forEach { candidate ->
                FilterChip(
                    selected = type == candidate,
                    onClick = { type = candidate },
                    label = { Text(candidate.label()) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        if (type == AiProviderType.Custom) {
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("Base URL (OpenAI-compatible)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        } else {
            Text(
                "Base URL: ${defaultBaseUrl(type)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text("API key") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { keyVisible = !keyVisible }) {
                    Icon(
                        if (keyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (keyVisible) "Hide API key" else "Show API key",
                    )
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = model,
            onValueChange = { model = it },
            label = { Text("Model id") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        Spacer(Modifier.height(8.dp))
        Text("Temperature: %.2f".format(temperature), style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = temperature,
            onValueChange = { temperature = it },
            valueRange = 0f..1f,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = maxTokensText,
            onValueChange = { maxTokensText = it.filter { ch -> ch.isDigit() } },
            label = { Text("Max tokens") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FlButton("Save", onClick = { onSave(buildConfig()) }, enabled = model.isNotBlank())
            FlOutlinedButton(
                "Test",
                onClick = { onTest(buildConfig()) },
                enabled = !testing && model.isNotBlank() && apiKey.isNotBlank(),
            )
            FlTextButton("Cancel", onClick = onCancel)
        }
    }
}

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

/**
 * Deep link to this app's system settings page. This is the ONE sanctioned
 * exception to the in-app-only flow: after a "don't ask again" permission
 * denial the OS offers no in-app recovery path, so the system page is the only
 * way for the user to re-enable notifications.
 */
private fun openAppSystemSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private fun AiProviderType.label(): String =
    when (this) {
        AiProviderType.OpenRouter -> "OpenRouter"
        AiProviderType.NvidiaNim -> "NVIDIA NIM"
        AiProviderType.Custom -> "Custom"
    }

private fun defaultBaseUrl(type: AiProviderType): String =
    when (type) {
        AiProviderType.OpenRouter -> "https://openrouter.ai/api/v1"
        AiProviderType.NvidiaNim -> "https://integrate.api.nvidia.com/v1"
        AiProviderType.Custom -> "https://api.openai.com/v1"
    }
