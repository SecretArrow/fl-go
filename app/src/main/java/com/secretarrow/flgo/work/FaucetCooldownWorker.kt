package com.secretarrow.flgo.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.notifications.NotificationTiming
import com.secretarrow.flgo.core.notifications.Notifier
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/**
 * Faucet cooldown watch (periodic 24h, matching the 86400s faucet window):
 * refreshes the faucet status snapshot (best-effort) and posts the "faucet
 * ready" notification only when the ACTIVE wallet is actually claim-eligible,
 * faucet reminders are enabled and quiet hours allow it. Precise one-time
 * follow-ups at the faucet-computed moment are handled by [FaucetReadyWorker];
 * this worker keeps its coarse daily reminder role.
 */
@HiltWorker
class FaucetCooldownWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val settingsRepo: SettingsRepository,
        private val faucetRepo: FaucetRepository,
        private val walletRepo: WalletRepository,
        private val notifier: Notifier,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            runCatching { faucetRepo.refreshStatus() }
            val prefs =
                runCatching { settingsRepo.settings.first().notifications }.getOrNull()
                    ?: return Result.success()
            val account =
                runCatching { walletRepo.activeAccount.first() }.getOrNull()
                    ?: return Result.success()
            val eligible =
                runCatching { faucetRepo.claimEligibility(account.id).eligible }.getOrDefault(false)
            if (eligible && !NotificationTiming.isQuietHours(prefs)) {
                notifier.postFaucetReady(prefs.faucetReminderEnabled)
            }
            return Result.success()
        }

        companion object {
            const val UNIQUE_NAME = "faucet_cooldown"
        }
    }
