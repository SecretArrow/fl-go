package com.secretarrow.flgo.feature.wallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.data.repo.WalletRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Batch creation state: configuration, chunked progress and the completion
 * summary. The wallet cap (1000) is enforced before anything is generated and
 * the batch size itself is bounded by [BatchCreateViewModel.MAX_BATCH].
 */
data class BatchCreateUiState(
    val walletCount: Int = 0,
    val maxWallets: Int = WalletRepository.MAX_WALLETS,
    val count: Int = 10,
    val words: Int = 12,
    val namePrefix: String = "Wallet",
    val running: Boolean = false,
    val created: Int = 0,
    val total: Int = 0,
    val finished: Boolean = false,
    val cancelled: Boolean = false,
    val createdCount: Int = 0,
    val firstNewAddress: String? = null,
    val error: String? = null,
) {
    /** Slots left before the 1000-wallet cap is reached. */
    val remainingToCap: Int get() = (maxWallets - walletCount).coerceAtLeast(0)

    /** The start button is enabled only for a legal, in-cap batch. */
    val canStart: Boolean
        get() = !running && !finished && count in 1..BatchCreateViewModel.MAX_BATCH && count <= remainingToCap
}

/**
 * Batch create: generates up to [MAX_BATCH] wallets per run by calling
 * [WalletRepository.createWallets] in chunks of [CHUNK_SIZE] so progress is
 * visible and the run can be stopped between chunks. The active wallet is
 * never changed by batch creation.
 */
@HiltViewModel
class BatchCreateViewModel
    @Inject
    constructor(
        private val walletRepo: WalletRepository,
    ) : ViewModel() {
        private val state = MutableStateFlow(BatchCreateUiState())
        val uiState: StateFlow<BatchCreateUiState> = state.asStateFlow()

        @Volatile
        private var cancelRequested = false

        init {
            viewModelScope.launch {
                walletRepo.accounts
                    // A DataStore/Room read failure must not crash the scope.
                    .catch { emit(emptyList()) }
                    .collect { accounts ->
                        state.update { it.copy(walletCount = accounts.size.coerceAtMost(it.maxWallets)) }
                    }
            }
        }

        /** Batch size, coerced into 1..[MAX_BATCH]. */
        fun setCount(count: Int) {
            if (state.value.running) return
            state.update { it.copy(count = count.coerceIn(1, MAX_BATCH)) }
        }

        /** Recovery phrase length: 12 or 24 words. */
        fun setWords(words: Int) {
            if (state.value.running) return
            if (words == 12 || words == 24) state.update { it.copy(words = words) }
        }

        fun onNamePrefixChange(prefix: String) {
            if (state.value.running) return
            state.update { it.copy(namePrefix = prefix.take(32)) }
        }

        /** Starts the chunked run; refused (inline error) when the cap is in the way. */
        fun start() {
            val current = state.value
            if (current.running) return
            if (current.remainingToCap <= 0) {
                state.update {
                    it.copy(error = "Wallet cap reached — ${it.maxWallets} of ${it.maxWallets} wallets already stored.")
                }
                return
            }
            if (current.count !in 1..MAX_BATCH || current.count > current.remainingToCap) {
                state.update { it.copy(error = "Only ${it.remainingToCap} wallet slots remain — reduce the batch size.") }
                return
            }
            val planned = current.count.coerceAtMost(current.remainingToCap)
            cancelRequested = false
            state.update {
                it.copy(
                    running = true,
                    total = planned,
                    created = 0,
                    error = null,
                    cancelled = false,
                    finished = false,
                    createdCount = 0,
                    firstNewAddress = null,
                )
            }
            viewModelScope.launch {
                var firstAddress: String? = null
                try {
                    while (state.value.created < planned) {
                        if (cancelRequested) break
                        val chunk = minOf(CHUNK_SIZE, planned - state.value.created)
                        val accounts =
                            walletRepo.createWallets(
                                count = chunk,
                                words = state.value.words,
                                namePrefix = effectivePrefix(state.value.namePrefix),
                            )
                        if (firstAddress == null) firstAddress = accounts.firstOrNull()?.address
                        state.update { it.copy(created = (it.created + accounts.size).coerceAtMost(planned)) }
                    }
                    state.update {
                        it.copy(
                            running = false,
                            finished = true,
                            cancelled = cancelRequested,
                            createdCount = it.created,
                            firstNewAddress = firstAddress,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    state.update {
                        it.copy(
                            running = false,
                            finished = true,
                            cancelled = false,
                            createdCount = it.created,
                            firstNewAddress = firstAddress,
                            error = "Batch creation stopped: ${e.message ?: "unknown error"}.",
                        )
                    }
                }
            }
        }

        /** Stops the run after the chunk currently in flight completes. */
        fun cancel() {
            if (state.value.running) cancelRequested = true
        }

        /** Back to the configuration form (after a finished/cancelled/failed run). */
        fun reset() {
            if (state.value.running) return
            state.update {
                it.copy(
                    finished = false,
                    cancelled = false,
                    created = 0,
                    total = 0,
                    createdCount = 0,
                    firstNewAddress = null,
                    error = null,
                )
            }
        }

        fun dismissError() {
            state.update { it.copy(error = null) }
        }

        private fun effectivePrefix(prefix: String): String = prefix.trim().ifBlank { "Wallet" }

        companion object {
            /** Upper bound of one batch (per the faucet/wallet UX contract). */
            const val MAX_BATCH = 50

            /** Wallets are inserted in transactions of at most this size. */
            const val CHUNK_SIZE = 10
        }
    }
