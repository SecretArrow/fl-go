package com.secretarrow.flgo.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.core.data.model.ThemeMode
import com.secretarrow.flgo.core.data.repo.AiRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.util.BackupExporter
import com.secretarrow.flgo.di.IoDispatcher
import com.secretarrow.flgo.work.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Inline outcome of a backup export/import attempt. Rendered as an
 * [com.secretarrow.flgo.core.designsystem.InlineBanner] — never a snackbar or toast.
 */
data class BackupResult(
    val ok: Boolean,
    val message: String,
)

@Suppress("TooManyFunctions")
@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        private val settingsRepo: SettingsRepository,
        private val aiRepo: AiRepository,
        private val bridge: FlCoreBridge,
        private val walletRepo: WalletRepository,
        private val workScheduler: WorkScheduler,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        /** One saved provider with a display-only masked API key. */
        data class ProviderCardUi(
            val config: AiProviderConfig,
            val maskedKey: String,
        )

        data class TestResult(
            val ok: Boolean,
            val message: String,
        )

        data class UiState(
            val loading: Boolean = true,
            val settings: AppSettings = AppSettings(),
            val providers: List<ProviderCardUi> = emptyList(),
            val activeConfigId: String? = null,
            val testing: Boolean = false,
            val testResult: TestResult? = null,
            val error: String? = null,
            val walletCount: Int = 0,
            val backupBusy: Boolean = false,
            val backupResult: BackupResult? = null,
        )

        private val _uiState = MutableStateFlow(UiState())
        val uiState: StateFlow<UiState> = _uiState.asStateFlow()

        init {
            viewModelScope.launch {
                settingsRepo.settings
                    .catch { e ->
                        // A corrupted settings store must not crash Settings;
                        // surface the inline error and continue with defaults
                        // (mirrors the provider-list guard below).
                        _uiState.update {
                            it.copy(
                                error =
                                    "Stored settings could not be read (${e.message ?: "unknown error"}). " +
                                        "Default settings are in use.",
                            )
                        }
                        emit(AppSettings())
                    }.collect { settings ->
                        _uiState.update { it.copy(settings = settings, loading = false) }
                    }
            }
            viewModelScope.launch {
                aiRepo.configs
                    .catch { e ->
                        _uiState.update {
                            it.copy(
                                error =
                                    "Stored AI providers could not be read (${e.message ?: "unknown error"}). " +
                                        "Re-enter the API keys.",
                            )
                        }
                        emit(emptyList())
                    }.collect { configs ->
                        _uiState.update { state ->
                            state.copy(providers = configs.map { it.toCard() })
                        }
                    }
            }
            viewModelScope.launch {
                aiRepo.activeConfig
                    .catch { emit(null) }
                    .collect { config -> _uiState.update { it.copy(activeConfigId = config?.id) } }
            }
            viewModelScope.launch {
                walletRepo.accounts
                    .catch { emit(emptyList()) }
                    .collect { accounts -> _uiState.update { it.copy(walletCount = accounts.size) } }
            }
        }

        fun saveProvider(config: AiProviderConfig) {
            viewModelScope.launch {
                try {
                    aiRepo.saveConfig(config)
                    _uiState.update { it.copy(testResult = null) }
                    syncActiveSetting()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update { it.copy(error = "Could not save provider: ${e.message ?: "unknown error"}") }
                }
            }
        }

        fun deleteProvider(id: String) {
            viewModelScope.launch {
                try {
                    val wasActive = _uiState.value.activeConfigId == id
                    aiRepo.deleteConfig(id)
                    if (wasActive) {
                        settingsRepo.update { it.copy(activeAiConfigId = null) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update { it.copy(error = "Could not delete provider: ${e.message ?: "unknown error"}") }
                }
            }
        }

        fun setActiveProvider(id: String?) {
            viewModelScope.launch {
                try {
                    aiRepo.setActiveConfig(id)
                    settingsRepo.update { it.copy(activeAiConfigId = id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update { it.copy(error = "Could not set active provider: ${e.message ?: "unknown error"}") }
                }
            }
        }

        /** Tests the endpoint; the banner shows "Connection OK: N models" or the error. */
        fun testProvider(config: AiProviderConfig) {
            viewModelScope.launch {
                _uiState.update { it.copy(testing = true, testResult = null) }
                val result =
                    try {
                        val models = bridge.aiModels(config)
                        TestResult(ok = true, message = "Connection OK: ${models.size} models")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        TestResult(ok = false, message = "Connection failed: ${e.message ?: "unknown error"}")
                    }
                _uiState.update { it.copy(testing = false, testResult = result) }
            }
        }

        /**
         * Persists the toggle and (re-)applies the background schedule: an
         * enabled reminder is re-scheduled at the stored hour:minute, a
         * disabled one cancels the unique work entirely.
         */
        fun setDailyReminder(enabled: Boolean) =
            updateSettings(
                { saved ->
                    workScheduler.scheduleDailyReminder(
                        enabled = enabled,
                        hour = saved.notifications.reminderHour,
                        minute = saved.notifications.reminderMinute,
                    )
                },
            ) { it.copy(notifications = it.notifications.copy(dailyReminderEnabled = enabled)) }

        fun setFaucetReminder(enabled: Boolean) =
            updateSettings {
                it.copy(notifications = it.notifications.copy(faucetReminderEnabled = enabled))
            }

        fun setSnapshotAlerts(enabled: Boolean) =
            updateSettings {
                it.copy(notifications = it.notifications.copy(snapshotAlertsEnabled = enabled))
            }

        fun setAiAlerts(enabled: Boolean) =
            updateSettings {
                it.copy(notifications = it.notifications.copy(aiAlertsEnabled = enabled))
            }

        fun setQuietHours(enabled: Boolean) =
            updateSettings {
                it.copy(notifications = it.notifications.copy(quietHoursEnabled = enabled))
            }

        fun setQuietWindow(
            startHour: Int,
            endHour: Int,
        ) = updateSettings {
            it.copy(
                notifications =
                    it.notifications.copy(
                        quietStartHour = startHour.coerceIn(0, 23),
                        quietEndHour = endHour.coerceIn(0, 23),
                    ),
            )
        }

        /**
         * Persists the cadence choice and re-enqueues the affected periodic
         * jobs (balance sync, announcement monitor, claim reconcile) with
         * [com.secretarrow.flgo.work.SyncScheduler.applyReminderCadence] —
         * clamps and per-job semantics are decided there.
         */
        fun setReminderFrequency(hours: Int) =
            updateSettings(
                { saved -> workScheduler.applyReminderCadence(saved.notifications.reminderFrequencyHours) },
            ) { it.copy(notifications = it.notifications.copy(reminderFrequencyHours = hours.coerceIn(1, 72))) }

        fun setCustomRpcUrl(url: String) =
            updateSettings {
                it.copy(customRpcUrl = url.trim().takeIf { trimmed -> trimmed.isNotEmpty() })
            }

        /** Persists the theme choice (System follows the device setting). */
        fun setThemeMode(mode: ThemeMode) =
            updateSettings {
                it.copy(themeMode = mode)
            }

        /** Faucet-ready alerts for the active wallet. */
        fun setFaucetReadyAlerts(enabled: Boolean) =
            updateSettings {
                it.copy(notifications = it.notifications.copy(faucetReadyAlerts = enabled))
            }

        /** New-announcement alerts (docs changes, releases, faucet events). */
        fun setAnnouncementAlerts(enabled: Boolean) =
            updateSettings {
                it.copy(notifications = it.notifications.copy(announcementAlerts = enabled))
            }

        /** Opt-in auto-claim for the active wallet (never for captcha-gated pools). */
        fun setAutoClaim(enabled: Boolean) =
            updateSettings {
                it.copy(notifications = it.notifications.copy(autoClaimEnabled = enabled))
            }

        /**
         * Persists the reminder time and re-schedules the unique daily
         * reminder work with the saved hour:minute (cancels it when the
         * reminder is disabled).
         */
        fun setReminderTime(
            hour: Int,
            minute: Int,
        ) = updateSettings(
            { saved ->
                workScheduler.scheduleDailyReminder(
                    enabled = saved.notifications.dailyReminderEnabled,
                    hour = saved.notifications.reminderHour,
                    minute = saved.notifications.reminderMinute,
                )
            },
        ) {
            it.copy(
                notifications =
                    it.notifications.copy(
                        reminderHour = hour.coerceIn(0, 23),
                        reminderMinute = minute.coerceIn(0, 59),
                    ),
            )
        }

        fun setAppLock(enabled: Boolean) = updateSettings { it.copy(appLockEnabled = enabled) }

        fun clearError() {
            _uiState.update { it.copy(error = null) }
        }

        fun clearBackupResult() {
            _uiState.update { it.copy(backupResult = null) }
        }

        // -----------------------------------------------------------------
        // Encrypted multi-wallet backup (v2 format, see BackupExporter).
        // The file byte IO lives behind [write] / [read] lambdas supplied by
        // the UI (SAF content resolver) so the ViewModel stays testable and
        // free of Android Context. Secrets exist in memory only for the
        // duration of the call and are never logged.
        // -----------------------------------------------------------------

        /**
         * Builds the encrypted backup of every stored wallet and hands the
         * payload to [write], which persists it (e.g. to a SAF URI) and
         * returns an error message, or null on success.
         */
        fun exportBackup(
            passphrase: String,
            write: (ByteArray) -> String?,
        ) {
            if (!isBackupPassphraseAcceptable(passphrase)) {
                setBackupResult(ok = false, message = BACKUP_PASSPHRASE_ERROR)
                return
            }
            viewModelScope.launch {
                _uiState.update { it.copy(backupBusy = true, backupResult = null) }
                val result =
                    withContext(ioDispatcher) {
                        runCatching { BackupExporter.export(walletRepo, passphrase) }
                            .fold(
                                onSuccess = { bytes ->
                                    // Distinguish a typed write error (message) from a thrown one.
                                    runCatching { write(bytes) }.fold(
                                        onSuccess = { writeError ->
                                            if (writeError == null) {
                                                BackupResult(
                                                    ok = true,
                                                    message = "Encrypted backup saved (${_uiState.value.walletCount} wallet(s)).",
                                                )
                                            } else {
                                                BackupResult(ok = false, message = writeError)
                                            }
                                        },
                                        onFailure = { writeFailure ->
                                            BackupResult(
                                                ok = false,
                                                message =
                                                    "Could not write the backup file: " +
                                                        "${writeFailure.message ?: "unknown error"}",
                                            )
                                        },
                                    )
                                },
                                onFailure = { failure ->
                                    BackupResult(
                                        ok = false,
                                        message = "Could not create the backup: ${failure.message ?: "unknown error"}",
                                    )
                                },
                            )
                    }
                _uiState.update { it.copy(backupBusy = false, backupResult = result) }
            }
        }

        /**
         * Reads a backup payload through [read], validates it and restores
         * every wallet it contains. Duplicate addresses (already stored or
         * repeated inside the file) are skipped; entries that fail to import
         * are counted, never thrown. The previously active wallet stays
         * active after a restore into a populated device.
         */
        fun importBackup(
            read: () -> ByteArray?,
            passphrase: String,
        ) {
            if (!isBackupPassphraseAcceptable(passphrase)) {
                setBackupResult(ok = false, message = BACKUP_PASSPHRASE_ERROR)
                return
            }
            viewModelScope.launch {
                _uiState.update { it.copy(backupBusy = true, backupResult = null) }
                val result =
                    withContext(ioDispatcher) {
                        val payload =
                            runCatching { read() }.getOrNull()
                        if (payload == null) {
                            BackupResult(
                                ok = false,
                                message = "Could not read the backup file (missing, unreadable or too large).",
                            )
                        } else {
                            importPayload(payload, passphrase)
                        }
                    }
                _uiState.update { it.copy(backupBusy = false, backupResult = result) }
            }
        }

        /** Restores one decoded backup document; all failures are reported, none thrown. */
        private suspend fun importPayload(
            payload: ByteArray,
            passphrase: String,
        ): BackupResult {
            val knownAddresses =
                runCatching {
                    walletRepo.accounts
                        .first()
                        .map { it.address }
                        .toSet()
                }.getOrDefault(emptySet())
            val parsed = BackupExporter.importBackup(payload, passphrase, knownAddresses)
            if (parsed.error != null) return BackupResult(ok = false, message = parsed.error)
            if (parsed.imported.isEmpty()) {
                return BackupResult(
                    ok = true,
                    message = "Nothing to import (${parsed.skippedDuplicates} duplicate wallet(s) skipped).",
                )
            }
            val previouslyActiveId = runCatching { walletRepo.activeAccount.first()?.id }.getOrNull()
            var imported = 0
            var failed = 0
            var firstImportedId: String? = null
            for (wallet in parsed.imported) {
                try {
                    val account = walletRepo.importWallet(wallet.name.ifBlank { "Imported wallet" }, wallet.mnemonic)
                    if (firstImportedId == null) firstImportedId = account.id
                    imported++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                }
            }
            // importWallet makes every new wallet active — put the user's
            // original choice back (or fall back to the first restored one).
            val targetActiveId = previouslyActiveId ?: firstImportedId
            if (targetActiveId != null) runCatching { walletRepo.setActive(targetActiveId) }
            val message =
                buildString {
                    append("Imported ").append(imported).append(" wallet(s)")
                    if (parsed.skippedDuplicates > 0) append(", ").append(parsed.skippedDuplicates).append(" duplicate(s) skipped")
                    if (failed > 0) append(", ").append(failed).append(" failed")
                    append(".")
                }
            return BackupResult(ok = failed == 0, message = message)
        }

        private fun isBackupPassphraseAcceptable(passphrase: String): Boolean = passphrase.length >= MIN_BACKUP_PASSPHRASE_LENGTH

        private fun setBackupResult(
            ok: Boolean,
            message: String,
        ) {
            _uiState.update { it.copy(backupResult = BackupResult(ok = ok, message = message)) }
        }

        /** Mirrors the repo-side active config into AppSettings.activeAiConfigId. */
        private suspend fun syncActiveSetting() {
            val active = runCatching { aiRepo.activeConfig.first() }.getOrNull()
            settingsRepo.update { s ->
                if (s.activeAiConfigId == active?.id) s else s.copy(activeAiConfigId = active?.id)
            }
        }

        /**
         * Persists [transform] and hands the resulting settings to [onSaved]
         * (used to re-apply the background schedule). The re-read happens
         * through the settings flow, so the hook always sees the persisted
         * values; failures surface on the shared inline error banner.
         */
        private fun updateSettings(
            // onSaved comes FIRST so ordinary call sites can pass the transform
            // as a trailing lambda (trailing lambdas bind to the last parameter).
            onSaved: suspend (AppSettings) -> Unit = {},
            transform: (AppSettings) -> AppSettings,
        ) {
            viewModelScope.launch {
                try {
                    settingsRepo.update(transform)
                    onSaved(settingsRepo.settings.first())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update { it.copy(error = "Could not save settings: ${e.message ?: "unknown error"}") }
                }
            }
        }

        private fun AiProviderConfig.toCard(): ProviderCardUi =
            ProviderCardUi(
                config = this,
                maskedKey = apiKey.takeIf { it.isNotEmpty() }?.let { "••••" + it.takeLast(4) } ?: "No key set",
            )

        companion object {
            /** Short passphrases would make brute-forcing the backup file trivial. */
            internal const val MIN_BACKUP_PASSPHRASE_LENGTH = 8

            internal const val BACKUP_PASSPHRASE_ERROR = "Passphrase must be at least 8 characters."
        }
    }
