package com.secretarrow.flgo.feature.wallet

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.data.db.ActivityEventEntity
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.DidKey
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.ActivityRepository
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Account detail UI state. NotFound covers both deleted accounts and stale ids. */
sealed interface AccountDetailUiState {
    data object Loading : AccountDetailUiState

    data object NotFound : AccountDetailUiState

    data class Content(
        val account: WalletAccount,
        val isActive: Boolean,
        val seedVisible: Boolean,
        val seed: String?,
        val refreshing: Boolean,
        val confirmDelete: Boolean,
        val error: String?,
        val did: DidKey? = null,
        val didBusy: Boolean = false,
        val didSignature: String? = null,
        val didUrl: String? = null,
        val activity: List<ActivityEventEntity> = emptyList(),
        val claims: List<ClaimRecord> = emptyList(),
        /** null = idle; true = encrypted backup on clipboard; false = copy failed. */
        val backupCopied: Boolean? = null,
    ) : AccountDetailUiState

    data class Error(
        val message: String,
    ) : AccountDetailUiState
}

/**
 * Account detail: balance + QR code, hold-to-reveal seed (wrapped in
 * [com.secretarrow.flgo.core.designsystem.SecureReveal] with copy), per-account
 * DID identity (sign messages, technocore signed lane), faucet claim history +
 * claim state, wallet activity log and delete with inline confirmation.
 *
 * Seed reveal note (documented decision): androidx.biometric's BiometricPrompt
 * requires a FragmentActivity, but MainActivity is a ComponentActivity — so the
 * seed is protected with a hold-to-reveal control plus a warning banner instead
 * of a biometric gate. The decrypted phrase only exists in memory while held.
 */
@HiltViewModel
class AccountDetailViewModel
    @Inject
    constructor(
        private val walletRepo: WalletRepository,
        private val activityRepo: ActivityRepository,
        private val faucetRepo: FaucetRepository,
        savedStateHandle: SavedStateHandle,
    ) : ViewModel() {
        private data class Live(
            val seedVisible: Boolean = false,
            val seed: String? = null,
            val refreshing: Boolean = false,
            val confirmDelete: Boolean = false,
            val error: String? = null,
            val did: DidKey? = null,
            val didBusy: Boolean = false,
            val didSignature: String? = null,
            val didUrl: String? = null,
            val backupCopied: Boolean? = null,
        )

        private val live = MutableStateFlow(Live())
        private val retryTick = MutableStateFlow(0)

        /** SavedStateHandle is the primary id source; the screen supplies the nav key. */
        private val accountIdFlow = MutableStateFlow(savedStateHandle.get<String>(ACCOUNT_ID_KEY).orEmpty())

        @OptIn(ExperimentalCoroutinesApi::class)
        private val accountFlow: Flow<WalletAccount?> =
            accountIdFlow.flatMapLatest { id ->
                if (id.isEmpty()) {
                    flowOf<WalletAccount?>(null)
                } else {
                    walletRepo.accounts.map { list -> list.firstOrNull { it.id == id } }
                }
            }

        @OptIn(ExperimentalCoroutinesApi::class)
        private val activityFlow: Flow<List<ActivityEventEntity>> =
            accountIdFlow.flatMapLatest { id ->
                if (id.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    activityRepo.forAccount(id)
                }
            }

        @OptIn(ExperimentalCoroutinesApi::class)
        private val claimsFlow: Flow<List<ClaimRecord>> =
            accountIdFlow.flatMapLatest { id ->
                if (id.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    faucetRepo.claimsFor(id)
                }
            }

        @OptIn(ExperimentalCoroutinesApi::class)
        val uiState: StateFlow<AccountDetailUiState> =
            retryTick
                .flatMapLatest {
                    combine(accountFlow, walletRepo.activeAccount, live, activityFlow, claimsFlow) {
                        account,
                        active,
                        liveState,
                        activity,
                        claims,
                        ->
                        if (account == null) {
                            AccountDetailUiState.NotFound
                        } else {
                            AccountDetailUiState.Content(
                                account = account,
                                isActive = active?.id == account.id,
                                seedVisible = liveState.seedVisible,
                                seed = liveState.seed,
                                refreshing = liveState.refreshing,
                                confirmDelete = liveState.confirmDelete,
                                error = liveState.error,
                                did = liveState.did,
                                didBusy = liveState.didBusy,
                                didSignature = liveState.didSignature,
                                didUrl = liveState.didUrl,
                                activity = activity,
                                claims = claims,
                                backupCopied = liveState.backupCopied,
                            )
                        }
                    }
                }.catch { emit(AccountDetailUiState.Error("Could not load this account. ${it.message ?: ""}".trim())) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AccountDetailUiState.Loading)

        /** The nav key carries the id; the handle may be empty depending on the nav host. */
        fun setAccountId(id: String) {
            if (accountIdFlow.value != id) accountIdFlow.value = id
        }

        /** Re-subscribes the underlying flows (retry action for the Error state). */
        fun retry() {
            retryTick.value = retryTick.value + 1
        }

        fun refreshBalance() {
            val id = accountIdFlow.value
            if (id.isEmpty()) return
            live.update { it.copy(refreshing = true) }
            viewModelScope.launch {
                runCatching { walletRepo.refreshBalance(id) }
                    .onSuccess { live.update { it.copy(refreshing = false, error = null) } }
                    .onFailure {
                        live.update { it.copy(refreshing = false, error = "Balance refresh failed — you may be offline.") }
                    }
            }
        }

        /** Hold-to-reveal: decrypts the phrase while the user keeps holding the card. */
        fun onSeedHoldStarted() {
            val id = accountIdFlow.value
            if (id.isEmpty()) return
            live.update { it.copy(seedVisible = true) }
            viewModelScope.launch {
                runCatching { walletRepo.revealMnemonic(id) }
                    .onSuccess { seed ->
                        // The user may release the hold before the slow decrypt
                        // finishes — never repopulate the plaintext after that.
                        live.update { if (it.seedVisible) it.copy(seed = seed) else it }
                    }
                    .onFailure { e ->
                        live.update {
                            it.copy(seedVisible = false, error = "Could not unlock the phrase: ${e.message ?: "unknown error"}.")
                        }
                    }
            }
        }

        /** Clears the decrypted phrase from memory as soon as the hold ends. */
        fun onSeedHoldEnded() {
            live.update { it.copy(seedVisible = false, seed = null) }
        }

        /**
         * Decrypts the recovery phrase and hands it to [action] together with the
         * user's backup passphrase. [action] runs the (suspend) clipboard copy —
         * the heavy PBKDF2/AES work happens on IO inside the exporter, never on
         * the main thread. The decrypted phrase only exists inside this call and
         * the outcome (true = copied, false = failed) is surfaced as an inline
         * banner via [AccountDetailUiState.Content.backupCopied].
         */
        fun exportBackup(
            passphrase: CharArray,
            action: suspend (phrase: String, passphrase: CharArray) -> Boolean,
        ) {
            val id = accountIdFlow.value
            if (id.isEmpty()) return
            live.update { it.copy(error = null, backupCopied = null) }
            viewModelScope.launch {
                try {
                    val phrase = walletRepo.revealMnemonic(id)
                    val copied = action(phrase, passphrase)
                    live.update { it.copy(backupCopied = copied) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.update { it.copy(error = "Backup failed: ${e.message ?: "unknown error"}.") }
                }
            }
        }

        /** Clears the inline backup outcome banner. */
        fun clearBackupResult() {
            live.update { it.copy(backupCopied = null) }
        }

        fun setActive() {
            val id = accountIdFlow.value
            if (id.isEmpty()) return
            viewModelScope.launch { walletRepo.setActive(id) }
        }

        /** Loads (lazily creating) the per-account DID identity. */
        fun loadDid() {
            val id = accountIdFlow.value
            if (id.isEmpty()) return
            if (live.value.did != null || live.value.didBusy) return
            live.update { it.copy(didBusy = true) }
            viewModelScope.launch {
                runCatching { walletRepo.did(id) }
                    .onSuccess { key -> live.update { it.copy(did = key, didBusy = false) } }
                    .onFailure { e ->
                        live.update {
                            it.copy(didBusy = false, error = "Could not load the DID identity: ${e.message ?: "unknown error"}.")
                        }
                    }
            }
        }

        /** Signs a user-provided message with the account DID and builds the signed say-URL. */
        fun signWithDid(message: String) {
            val id = accountIdFlow.value
            if (id.isEmpty()) return
            val text = message.trim()
            if (text.isEmpty()) {
                live.update { it.copy(error = "Type a short message to sign first.") }
                return
            }
            val account = (uiState.value as? AccountDetailUiState.Content)?.account ?: return
            live.update { it.copy(didBusy = true, didSignature = null, didUrl = null) }
            viewModelScope.launch {
                runCatching { walletRepo.did(id) }
                    .mapCatching { key ->
                        val signature = walletRepo.didSign(id, text)
                        val url = walletRepo.technocoreSayUrl(id, room = "flop", nick = account.name.trim().ifBlank { "anon" }, text = text)
                        Triple(key, signature, url)
                    }.onSuccess { (key, signature, url) ->
                        live.update {
                            it.copy(did = key, didBusy = false, didSignature = signature, didUrl = url, error = null)
                        }
                    }.onFailure { e ->
                        live.update {
                            it.copy(didBusy = false, error = "Signing failed: ${e.message ?: "unknown error"}.")
                        }
                    }
            }
        }

        fun clearDidResult() {
            live.update { it.copy(didSignature = null, didUrl = null) }
        }

        fun requestDelete() {
            live.update { it.copy(confirmDelete = true) }
        }

        fun cancelDelete() {
            live.update { it.copy(confirmDelete = false) }
        }

        fun delete() {
            val id = accountIdFlow.value
            if (id.isEmpty()) return
            viewModelScope.launch {
                runCatching { walletRepo.delete(id) }
                    .onFailure { e ->
                        live.update {
                            it.copy(confirmDelete = false, error = "Could not delete this account: ${e.message ?: "unknown error"}.")
                        }
                    }
                // On success the accounts flow emits without this account -> NotFound state.
            }
        }

        companion object {
            const val ACCOUNT_ID_KEY = "accountId"
        }
    }
