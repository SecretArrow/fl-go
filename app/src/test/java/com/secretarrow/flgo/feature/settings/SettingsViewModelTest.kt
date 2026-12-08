package com.secretarrow.flgo.feature.settings

import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.core.data.model.ThemeMode
import com.secretarrow.flgo.core.util.BackupExporter
import com.secretarrow.flgo.testing.FakeAiRepository
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.MainDispatcherRule
import com.secretarrow.flgo.testing.TEST_MNEMONIC_12
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testAiProviderConfig
import com.secretarrow.flgo.testing.testNotifications
import com.secretarrow.flgo.work.WorkScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settingsRepo = FakeSettingsRepository()
    private val aiRepo = FakeAiRepository()
    private val bridge = FakeFlCoreBridge()
    private val walletRepo = FakeWalletRepository()
    private val workScheduler = FakeWorkScheduler()

    @Test
    fun `init collects settings and providers`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(
                    firstRunDone = true,
                    appLockEnabled = true,
                    notifications = testNotifications(reminderHour = 8, reminderMinute = 45),
                )
            aiRepo.configsFlow.value = listOf(testAiProviderConfig(id = "cfg-1", apiKey = "sk-test-1234"))
            aiRepo.activeConfigFlow.value = aiRepo.configsFlow.value.single()
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()
            val state = vm.uiState.value

            assertTrue(!state.loading)
            assertTrue(state.settings.firstRunDone)
            assertTrue(state.settings.appLockEnabled)
            assertEquals(8, state.settings.notifications.reminderHour)
            assertEquals(45, state.settings.notifications.reminderMinute)
            assertEquals(listOf("cfg-1"), state.providers.map { it.config.id })
            assertEquals("••••1234", state.providers.single().maskedKey)
            assertEquals("cfg-1", state.activeConfigId)
        }

    @Test
    fun `a provider without a key shows a No key set label`() =
        runTest {
            aiRepo.configsFlow.value = listOf(testAiProviderConfig(id = "cfg-1", apiKey = ""))
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()

            assertEquals(
                "No key set",
                vm.uiState.value.providers
                    .single()
                    .maskedKey,
            )
        }

    @Test
    fun `testProvider reports the number of available models`() =
        runTest {
            bridge.aiModelsResult = listOf("model-a", "model-b", "model-c")
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()
            vm.testProvider(testAiProviderConfig(id = "cfg-1"))
            advanceUntilIdle()
            val state = vm.uiState.value

            assertTrue(!state.testing)
            assertEquals(SettingsViewModel.TestResult(ok = true, message = "Connection OK: 3 models"), state.testResult)
        }

    @Test
    fun `testProvider reports a failed connection`() =
        runTest {
            bridge.aiModelsError = java.io.IOException("connection refused")
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()
            vm.testProvider(testAiProviderConfig(id = "cfg-1"))
            advanceUntilIdle()

            assertEquals(
                SettingsViewModel.TestResult(ok = false, message = "Connection failed: connection refused"),
                vm.uiState.value.testResult,
            )
        }

    @Test
    fun `reminder time is coerced into the valid range`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()
            vm.setReminderTime(hour = 25, minute = 75)
            advanceUntilIdle()

            assertEquals(23, settingsRepo.settingsFlow.value.notifications.reminderHour)
            assertEquals(59, settingsRepo.settingsFlow.value.notifications.reminderMinute)
            // The unique daily reminder work is re-scheduled with the coerced time.
            assertEquals(listOf(Triple(true, 23, 59)), workScheduler.dailyReminderCalls)
        }

    @Test
    fun `setReminderTime reschedules the daily reminder with the saved time`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications(dailyReminderEnabled = true, reminderHour = 9))
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.setReminderTime(hour = 20, minute = 15)
            advanceUntilIdle()

            assertEquals(listOf(Triple(true, 20, 15)), workScheduler.dailyReminderCalls)
            assertTrue(workScheduler.cadenceCalls.isEmpty())
        }

    @Test
    fun `disabling the daily reminder cancels the scheduled work`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.setDailyReminder(false)
            advanceUntilIdle()

            // enabled=false is the cancel path of the scheduler seam.
            assertEquals(listOf(Triple(false, 9, 0)), workScheduler.dailyReminderCalls)
        }

    @Test
    fun `a reminder frequency change re-applies the cadence`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.setReminderFrequency(48)
            advanceUntilIdle()

            assertEquals(48, settingsRepo.settingsFlow.value.notifications.reminderFrequencyHours)
            assertEquals(listOf(48), workScheduler.cadenceCalls)
            assertTrue(workScheduler.dailyReminderCalls.isEmpty())
        }

    @Test
    fun `a corrupted settings store surfaces an inline error with defaults`() =
        runTest {
            settingsRepo.failSettings()
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()

            assertTrue(!vm.uiState.value.loading)
            assertEquals(AppSettings(), vm.uiState.value.settings)
            assertTrue(
                vm.uiState.value.error
                    ?.startsWith("Stored settings could not be read") == true,
            )
        }

    @Test
    fun `toggles persist through the settings repository`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()
            vm.setDailyReminder(false)
            vm.setFaucetReminder(false)
            vm.setSnapshotAlerts(false)
            vm.setAppLock(true)
            advanceUntilIdle()

            val notifications = settingsRepo.settingsFlow.value.notifications
            assertTrue(!notifications.dailyReminderEnabled)
            assertTrue(!notifications.faucetReminderEnabled)
            assertTrue(!notifications.snapshotAlertsEnabled)
            assertTrue(settingsRepo.settingsFlow.value.appLockEnabled)
        }

    @Test
    fun `deleting the active provider clears the mirrored active setting`() =
        runTest {
            val config = testAiProviderConfig(id = "cfg-1")
            aiRepo.configsFlow.value = listOf(config)
            aiRepo.activeConfigFlow.value = config
            settingsRepo.settingsFlow.value = AppSettings(activeAiConfigId = "cfg-1")
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()
            vm.deleteProvider("cfg-1")
            advanceUntilIdle()

            assertEquals(listOf("cfg-1"), aiRepo.deleteConfigCalls)
            assertNull(settingsRepo.settingsFlow.value.activeAiConfigId)
            assertNull(vm.uiState.value.activeConfigId)
        }

    @Test
    fun `setActiveProvider null clears the mirrored setting`() =
        runTest {
            settingsRepo.settingsFlow.value = AppSettings(activeAiConfigId = "cfg-1")
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)

            advanceUntilIdle()
            vm.setActiveProvider(null)
            advanceUntilIdle()

            assertEquals(listOf<String?>(null), aiRepo.setActiveConfigCalls)
            assertNull(settingsRepo.settingsFlow.value.activeAiConfigId)
        }

    @Test
    fun `a failing save surfaces an inline error`() =
        runTest {
            val config = testAiProviderConfig(id = "cfg-1")
            aiRepo.saveConfigError = java.io.IOException("disk full")
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.saveProvider(config)
            advanceUntilIdle()

            assertEquals("Could not save provider: disk full", vm.uiState.value.error)

            vm.clearError()
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun `theme mode persists through the settings repository`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.setThemeMode(ThemeMode.Light)
            advanceUntilIdle()
            assertEquals(ThemeMode.Light, settingsRepo.settingsFlow.value.themeMode)

            vm.setThemeMode(ThemeMode.Dark)
            advanceUntilIdle()
            assertEquals(ThemeMode.Dark, settingsRepo.settingsFlow.value.themeMode)

            vm.setThemeMode(ThemeMode.System)
            advanceUntilIdle()
            assertEquals(ThemeMode.System, settingsRepo.settingsFlow.value.themeMode)
        }

    @Test
    fun `faucet ready and announcement alerts persist through the settings repository`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.setFaucetReadyAlerts(false)
            vm.setAnnouncementAlerts(false)
            advanceUntilIdle()

            val notifications = settingsRepo.settingsFlow.value.notifications
            assertTrue(!notifications.faucetReadyAlerts)
            assertTrue(!notifications.announcementAlerts)
        }

    @Test
    fun `auto-claim opt-in persists through the settings repository`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.setAutoClaim(true)
            advanceUntilIdle()

            assertTrue(settingsRepo.settingsFlow.value.notifications.autoClaimEnabled)
        }

    // ------------------------------------------------------------------
    // Encrypted multi-wallet backup (Settings → Security)
    // ------------------------------------------------------------------

    private suspend fun TestScope.buildBackupPayload(vm: SettingsViewModel): ByteArray {
        var payload: ByteArray? = null
        vm.exportBackup("passphrase-123") { bytes ->
            payload = bytes
            null
        }
        advanceUntilIdle()
        return payload ?: throw AssertionError("backup payload was not produced")
    }

    @Test
    fun `exportBackup seals every wallet under the passphrase`() =
        runTest {
            walletRepo.accountsFlow.value =
                listOf(
                    testAccount(id = "a1", name = "One", address = "addr-1"),
                    testAccount(id = "a2", name = "Two", address = "addr-2"),
                )
            walletRepo.seeds["a1"] = TEST_MNEMONIC_12
            walletRepo.seeds["a2"] = TEST_MNEMONIC_12
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()
            assertEquals(2, vm.uiState.value.walletCount)

            var writtenRef: ByteArray? = null
            vm.exportBackup("passphrase-123") { bytes ->
                writtenRef = bytes
                null
            }
            advanceUntilIdle()

            val written = checkNotNull(writtenRef) { "backup payload was not written" }
            val result = checkNotNull(vm.uiState.value.backupResult) { "backup result was not set" }
            assertTrue(result.ok)
            assertEquals("Encrypted backup saved (2 wallet(s)).", result.message)
            assertTrue(written.size > 40)
            assertEquals("FLBK2", String(written.copyOfRange(0, 5), Charsets.US_ASCII))
            assertTrue(!vm.uiState.value.backupBusy)
        }

    @Test
    fun `importBackup restores every wallet into an empty device`() =
        runTest {
            val source = FakeWalletRepository()
            source.accountsFlow.value =
                listOf(
                    testAccount(id = "s1", name = "One", address = "addr-1"),
                    testAccount(id = "s2", name = "Two", address = "addr-2"),
                )
            source.seeds["s1"] = TEST_MNEMONIC_12
            source.seeds["s2"] = TEST_MNEMONIC_12
            val vmSource = SettingsViewModel(settingsRepo, aiRepo, bridge, source, workScheduler, mainDispatcherRule.dispatcher)
            val payload = buildBackupPayload(vmSource)

            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()
            vm.importBackup({ payload }, "passphrase-123")
            advanceUntilIdle()

            val result = checkNotNull(vm.uiState.value.backupResult) { "backup result was not set" }
            assertTrue(result.ok)
            assertEquals("Imported 2 wallet(s).", result.message)
            assertEquals(2, walletRepo.importWalletCalls.size)
            assertEquals(TEST_MNEMONIC_12, walletRepo.importWalletCalls[0].second)
            // Fresh restore: the first imported wallet becomes the active one.
            assertEquals(listOf("account-0"), walletRepo.setActiveCalls)
        }

    @Test
    fun `importBackup rejects a wrong passphrase without touching wallets`() =
        runTest {
            val source = FakeWalletRepository()
            source.accountsFlow.value = listOf(testAccount(id = "s1", name = "One", address = "addr-1"))
            source.seeds["s1"] = TEST_MNEMONIC_12
            val vmSource = SettingsViewModel(settingsRepo, aiRepo, bridge, source, workScheduler, mainDispatcherRule.dispatcher)
            val payload = buildBackupPayload(vmSource)

            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()
            vm.importBackup({ payload }, "totally-wrong")
            advanceUntilIdle()

            val result = checkNotNull(vm.uiState.value.backupResult) { "backup result was not set" }
            assertTrue(!result.ok)
            assertEquals(BackupExporter.ERROR_WRONG_PASSPHRASE, result.message)
            assertEquals(0, walletRepo.importWalletCalls.size)
        }

    @Test
    fun `importBackup skips wallets that already exist on this device`() =
        runTest {
            val source = FakeWalletRepository()
            source.accountsFlow.value =
                listOf(
                    testAccount(id = "s1", name = "One", address = "addr-1"),
                    testAccount(id = "s2", name = "Two", address = "addr-2"),
                )
            source.seeds["s1"] = TEST_MNEMONIC_12
            source.seeds["s2"] = TEST_MNEMONIC_12
            val vmSource = SettingsViewModel(settingsRepo, aiRepo, bridge, source, workScheduler, mainDispatcherRule.dispatcher)
            val payload = buildBackupPayload(vmSource)

            walletRepo.accountsFlow.value = listOf(testAccount(id = "a0", name = "Existing", address = "addr-1"))
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()
            vm.importBackup({ payload }, "passphrase-123")
            advanceUntilIdle()

            val result = checkNotNull(vm.uiState.value.backupResult) { "backup result was not set" }
            assertTrue(result.ok)
            assertEquals("Imported 1 wallet(s), 1 duplicate(s) skipped.", result.message)
            assertEquals(1, walletRepo.importWalletCalls.size)
        }

    @Test
    fun `a short passphrase fails fast without any file IO`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()
            var ioTouched = false
            vm.exportBackup("short") {
                ioTouched = true
                null
            }
            vm.importBackup(
                {
                    ioTouched = true
                    null
                },
                "short",
            )
            advanceUntilIdle()

            assertEquals(
                SettingsViewModel.BACKUP_PASSPHRASE_ERROR,
                vm.uiState.value.backupResult
                    ?.message,
            )
            assertTrue(!ioTouched)
        }

    @Test
    fun `exportBackup surfaces a failed file write as an inline error`() =
        runTest {
            walletRepo.accountsFlow.value = listOf(testAccount(id = "a1", name = "One", address = "addr-1"))
            walletRepo.seeds["a1"] = TEST_MNEMONIC_12
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.exportBackup("passphrase-123") { "Could not write the backup file" }
            advanceUntilIdle()

            val result = checkNotNull(vm.uiState.value.backupResult) { "backup result was not set" }
            assertTrue(!result.ok)
            assertEquals("Could not write the backup file", result.message)
        }

    @Test
    fun `importBackup reports an unreadable payload instead of crashing`() =
        runTest {
            val vm = SettingsViewModel(settingsRepo, aiRepo, bridge, walletRepo, workScheduler, mainDispatcherRule.dispatcher)
            advanceUntilIdle()

            vm.importBackup({ null }, "passphrase-123")
            advanceUntilIdle()

            val result = checkNotNull(vm.uiState.value.backupResult) { "backup result was not set" }
            assertTrue(!result.ok)
            assertTrue(result.message.startsWith("Could not read the backup file"))
        }
}

/** Records WorkScheduler calls so the scheduling seam is asserted without WorkManager. */
private class FakeWorkScheduler : WorkScheduler {
    /** (enabled, hour, minute) of every scheduleDailyReminder call (false = cancel). */
    val dailyReminderCalls = mutableListOf<Triple<Boolean, Int, Int>>()

    /** Every applyReminderCadence call. */
    val cadenceCalls = mutableListOf<Int>()

    override fun scheduleDailyReminder(
        enabled: Boolean,
        hour: Int,
        minute: Int,
    ) {
        dailyReminderCalls += Triple(enabled, hour, minute)
    }

    override fun applyReminderCadence(hours: Int) {
        cadenceCalls += hours
    }
}
