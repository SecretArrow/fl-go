package com.secretarrow.flgo.work

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.secretarrow.flgo.core.data.repo.FaucetRetryScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Ready checks closer than this to "now" are treated as already due (no-op). */
internal const val READY_CHECK_LEAD_MS = 5_000L

/**
 * Pure ready-check delay computation (extracted for tests): returns the delay
 * to wait before [FaucetReadyWorker] should run, or null when [atEpochMs] is
 * null or less than [READY_CHECK_LEAD_MS] away — a moment that close (or past)
 * is covered by the periodic cadence, so a one-time check would only stack.
 */
internal fun readyCheckDelay(
    nowMs: Long,
    atEpochMs: Long?,
): Long? {
    if (atEpochMs == null) return null
    val delayMs = atEpochMs - nowMs
    return if (delayMs < READY_CHECK_LEAD_MS) null else delayMs
}

/**
 * WorkManager-backed [FaucetRetryScheduler] for the faucet-v2 pipeline: the
 * repository computes the follow-up moment (Retry-After / nextEligibleAt) and
 * this class enqueues the unique one-time [FaucetReadyWorker]
 * ("faucet-ready-check") at exactly that moment, with
 * [ExistingWorkPolicy.REPLACE] so a better-informed moment always wins over an
 * older one. Both one-shots carry the CONNECTED constraint: a device that is
 * offline at the scheduled moment must not consume the check — it stays
 * enqueued until a connection is available. Ambiguous (`Unknown`) claim
 * outcomes additionally schedule the unique "faucet-reconcile-once"
 * [ClaimReconcileWorker] pass, which repeats the SAME nonce+signature instead
 * of waiting for the next periodic slot. Safe to call from any thread —
 * WorkManager is thread-safe and enqueues asynchronously.
 */
@Singleton
class FaucetRetrySchedulerImpl
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : FaucetRetryScheduler {
        override fun scheduleReadyCheck(atEpochMs: Long?) {
            val delayMs = readyCheckDelay(System.currentTimeMillis(), atEpochMs) ?: return
            WorkManager.getInstance(context).enqueueUniqueWork(
                FaucetReadyWorker.UNIQUE_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<FaucetReadyWorker>()
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                    .setConstraints(connectedConstraint())
                    .build(),
            )
        }

        override fun scheduleReconcileCheck(delayMs: Long) {
            if (delayMs <= 0L) return
            WorkManager.getInstance(context).enqueueUniqueWork(
                RECONCILE_ONCE_UNIQUE_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<ClaimReconcileWorker>()
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                    .setConstraints(connectedConstraint())
                    .build(),
            )
        }

        companion object {
            /** Unique name of the one-shot reconciliation pass. */
            const val RECONCILE_ONCE_UNIQUE_NAME = "faucet-reconcile-once"
        }
    }
