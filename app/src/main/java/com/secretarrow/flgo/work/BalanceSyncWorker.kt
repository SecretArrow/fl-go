package com.secretarrow.flgo.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.notifications.Notifier
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Periodic balance sync (every 6h, network required): refreshes the balance
 * of EVERY stored wallet (per-row cache updates) with bounded parallelism — at
 * most [MAX_PARALLEL_REFRESHES] RPC refreshes in flight — so a large wallet
 * park syncs without flooding the network. A single failing wallet never fails
 * the run: its error is swallowed for that wallet only, while IO failures
 * aggregate into [Result.retry] so WorkManager backs off.
 */
@HiltWorker
class BalanceSyncWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val walletRepo: WalletRepository,
        private val notifier: Notifier,
        private val settingsRepo: SettingsRepository,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            val accounts =
                try {
                    walletRepo.accounts.first()
                } catch (e: IOException) {
                    return Result.retry()
                } catch (e: Exception) {
                    return Result.failure()
                }
            val networkFailure = refreshAll(accounts)
            maybePostSnapshotAlert(settingsRepo, notifier)
            return if (networkFailure) Result.retry() else Result.success()
        }

        /**
         * Refreshes all [accounts] concurrently (bounded by the semaphore) and
         * returns true when any refresh failed with an IO error.
         */
        private suspend fun refreshAll(accounts: List<WalletAccount>): Boolean {
            val gate = Semaphore(MAX_PARALLEL_REFRESHES)
            val outcomes =
                coroutineScope {
                    accounts
                        .map { account ->
                            async {
                                runSuspendCatching {
                                    gate.withPermit { walletRepo.refreshBalance(account.id) }
                                }
                            }
                        }.awaitAll()
                }
            return outcomes.any { it.exceptionOrNull() is IOException }
        }

        companion object {
            const val UNIQUE_NAME = "balance_sync"

            /** Upper bound on concurrent balance RPC calls (network + battery friendly). */
            const val MAX_PARALLEL_REFRESHES = 8
        }
    }
