package com.secretarrow.flgo.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Claim reconciliation (periodic 6h, connected): retries Unknown-outcome claims
 * (repeating the same address+nonce+signature, never a fresh nonce) and
 * refreshes the cached faucet status snapshot. Both steps are best-effort — a
 * failing step must never fail or cancel the other; the next run retries while
 * the repository keeps the full audit trail.
 */
@HiltWorker
class ClaimReconcileWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val faucetRepo: FaucetRepository,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            // runSuspendCatching (not runCatching): cancellation must propagate.
            runSuspendCatching { faucetRepo.reconcile() }
            runSuspendCatching { faucetRepo.refreshStatus() }
            return Result.success()
        }

        companion object {
            const val UNIQUE_NAME = "claim_reconcile"
        }
    }
