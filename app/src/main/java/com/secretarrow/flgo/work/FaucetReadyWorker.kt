package com.secretarrow.flgo.work

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.NotificationPrefs
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.notifications.NotificationTiming
import com.secretarrow.flgo.core.notifications.Notifier
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.IOException
import kotlinx.coroutines.flow.first

/**
 * One-time ready check for the ACTIVE wallet, enqueued by
 * [FaucetRetrySchedulerImpl] at the faucet-computed moment (Retry-After /
 * nextEligibleAt) with a CONNECTED constraint — an offline device never
 * consumes the check, it stays enqueued until a connection exists. Runs when
 * faucet-ready alerts OR the opt-in auto-claim are enabled, and for the active
 * wallet only — the rest of the wallet park is served by the periodic cadence.
 *
 * - Auto-claim on: `FaucetRepository.claimEligibility()` first — an ineligible
 *   wallet is skipped with a log-safe reason (no addresses, no keys, no
 *   signature material), so the engine's local caps decide how often the
 *   worker actually fires. Eligible wallets run
 *   `FaucetRepository.claim(accountId, autoTriggered = true)`
 *   (per-IP caps, cooldowns and captcha-pool handling live in the repository),
 *   then a "granted" (with amount) or "failed" notification on the faucet
 *   channel. These outcome notifications are tied to the auto-claim opt-in,
 *   not to [NotificationPrefs.faucetReadyAlerts].
 * - Auto-claim off: when the wallet is claim-eligible, the "claim window open"
 *   notification on the faucet channel (gated by faucetReadyAlerts). The
 *   eligibility pass itself still runs during quiet hours — it refreshes the
 *   cached snapshot and claim state the periodic cadence reads — only the
 *   notification is silenced.
 *
 * Quiet hours silence every notification but never the claim itself. Failures
 * are mapped so that transport errors ([IOException] and the core-bridge
 * [FlCoreException] that wraps them, e.g. KotlinFlCore's
 * "network error: …") yield [Result.retry] with the default backoff — the
 * scheduled check must not be consumed by a dropped connection — and they
 * never surface the user-facing "Auto-claim failed" alert. Unexpected
 * non-transport failures give up without a notification either: real server
 * refusals arrive as `ClaimRecord` outcomes, never as exceptions. Cancellation
 * always propagates. Nothing is rescheduled here beyond the retry: the
 * periodic workers cover the remaining state.
 */
@HiltWorker
class FaucetReadyWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val settingsRepo: SettingsRepository,
        private val walletRepo: WalletRepository,
        private val faucetRepo: FaucetRepository,
        private val notifier: Notifier,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            val prefs =
                runSuspendCatching { settingsRepo.settings.first().notifications }.getOrNull()
                    ?: return Result.success()
            if (!prefs.faucetReadyAlerts && !prefs.autoClaimEnabled) return Result.success()
            val account =
                runSuspendCatching { walletRepo.activeAccount.first() }.getOrNull()
                    ?: return Result.success()
            return if (prefs.autoClaimEnabled) autoClaim(account.id, prefs) else notifyReadyWindow(account.id, prefs)
        }

        /**
         * Runs the opt-in auto claim and posts the outcome to the faucet
         * channel. The eligibility engine is consulted first: a wallet the
         * local estimate blocks (cooldown, drained pool, IP grant budget…)
         * is skipped before anything is signed. The logged reason is one of
         * the engine's fixed human strings — never account-identifying data.
         */
        private suspend fun autoClaim(
            accountId: String,
            prefs: NotificationPrefs,
        ): Result =
            runSuspendCatching { faucetRepo.claimEligibility(accountId) }.fold(
                onSuccess = { eligibility ->
                    if (!eligibility.eligible) {
                        Log.i(TAG, "auto-claim skipped: ${eligibility.reason}")
                        Result.success()
                    } else {
                        runSuspendCatching { faucetRepo.claim(accountId, autoTriggered = true) }.fold(
                            onSuccess = { record -> postClaimOutcome(record, prefs) },
                            onFailure = { failure -> failureToWorkerResult(failure) },
                        )
                    }
                },
                onFailure = { failure -> failureToWorkerResult(failure) },
            )

        /**
         * Quiet hours silence the outcome alerts but never the claim itself.
         * A granted (or refused / unknown / failed) record still posts its
         * outcome — server refusals are honest answers, not transport errors.
         */
        private suspend fun postClaimOutcome(
            record: ClaimRecord,
            prefs: NotificationPrefs,
        ): Result {
            if (NotificationTiming.isQuietHours(prefs)) return Result.success()
            if (record.kind == ClaimOutcomeKind.Granted) {
                notifier.postFaucetGranted(
                    enabled = prefs.autoClaimEnabled,
                    amountFlop = record.amountFlop ?: 0L,
                )
            } else {
                // Refused / unknown / failed auto claims surface as a failure;
                // the repository schedules any protocol-mandated retry itself.
                notifier.postFaucetClaimFailed(enabled = prefs.autoClaimEnabled)
            }
            return Result.success()
        }

        /**
         * Runs the ready-window check and posts the alert when the active
         * wallet is eligible. The eligibility consult happens even during
         * quiet hours (it hydrates the cached snapshot + claim state); quiet
         * hours only silence the notification. A transport failure retries —
         * the alert was scheduled for this exact window and must not be lost.
         */
        private suspend fun notifyReadyWindow(
            accountId: String,
            prefs: NotificationPrefs,
        ): Result =
            runSuspendCatching { faucetRepo.claimEligibility(accountId) }.fold(
                onSuccess = { eligibility ->
                    if (eligibility.eligible && !NotificationTiming.isQuietHours(prefs)) {
                        notifier.postFaucetReadyWindow(enabled = prefs.faucetReadyAlerts)
                    }
                    Result.success()
                },
                onFailure = { failure -> failureToWorkerResult(failure) },
            )

        /**
         * WorkManager mapping for a failed suspend call: transport failures
         * ([IOException] and the core-bridge [FlCoreException] wrapping them)
         * retry with the default backoff without nagging the user; anything
         * unexpected gives up — no user-facing notification, the periodic
         * cadence covers the state.
         */
        private fun failureToWorkerResult(failure: Throwable): Result =
            if (failure is IOException || failure is FlCoreException) {
                Result.retry()
            } else {
                Result.failure()
            }

        companion object {
            const val UNIQUE_NAME = "faucet-ready-check"
            private const val TAG = "FaucetReadyWorker"
        }
    }
