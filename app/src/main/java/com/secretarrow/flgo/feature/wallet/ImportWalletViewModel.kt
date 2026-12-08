package com.secretarrow.flgo.feature.wallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.WalletRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Import wizard state. [valid] is null while unchecked/unverifiable, true when
 * the core verified the phrase live, false for an invalid phrase.
 */
data class ImportWalletUiState(
    val mnemonic: String = "",
    val name: String = "",
    val checking: Boolean = false,
    val valid: Boolean? = null,
    val importing: Boolean = false,
    /** One-shot navigation event; cleared by [ImportWalletViewModel.consumeImportedAccount]. */
    val importedAccount: WalletAccount? = null,
    val error: String? = null,
)

@HiltViewModel
class ImportWalletViewModel
    @Inject
    constructor(
        private val walletRepo: WalletRepository,
        private val bridge: FlCoreBridge,
    ) : ViewModel() {
        private val state = MutableStateFlow(ImportWalletUiState())
        val uiState: StateFlow<ImportWalletUiState> = state.asStateFlow()

        private var verifyJob: Job? = null

        /** Updates the phrase and (debounced) re-verifies it live via the core. */
        fun onMnemonicChange(value: String) {
            if (state.value.importedAccount != null) return
            state.update { it.copy(mnemonic = value, valid = null) }
            verifyJob?.cancel()
            if (value.isBlank()) {
                // A blank field is never verified; reset synchronously so a
                // just-cancelled in-flight check cannot leave the flag stuck on.
                state.update { it.copy(checking = false) }
                return
            }
            verifyJob =
                viewModelScope.launch {
                    try {
                        state.update { it.copy(checking = true) }
                        delay(400)
                        val valid = runCatching { bridge.verifyMnemonic(value.trim()) }.getOrNull()
                        state.update { it.copy(checking = false, valid = valid) }
                    } finally {
                        // The job is cancelled whenever newer input arrives; the
                        // reset must also happen on cancellation, otherwise the
                        // "Checking your phrase…" banner sticks forever.
                        state.update { it.copy(checking = false) }
                    }
                }
        }

        fun onNameChange(value: String) {
            state.update { it.copy(name = value) }
        }

        /**
         * Consumes the one-shot navigation event: the screen calls this right
         * after opening the imported account, so a recomposition or a system
         * back from the detail screen can never re-push the same destination.
         */
        fun consumeImportedAccount() {
            state.update { it.copy(importedAccount = null) }
        }

        /** Imports the verified phrase; the screen navigates on [ImportWalletUiState.importedAccount]. */
        fun import() {
            val current = state.value
            if (current.importing || current.importedAccount != null) return
            if (current.valid != true) {
                state.update { it.copy(error = "This recovery phrase is not valid. Check every word and try again.") }
                return
            }
            state.update { it.copy(importing = true, error = null) }
            viewModelScope.launch {
                runCatching {
                    val name =
                        state.value.name
                            .trim()
                            .ifBlank { "Imported wallet" }
                    walletRepo.importWallet(name, state.value.mnemonic.trim())
                }.onSuccess { account ->
                    state.update { it.copy(importing = false, importedAccount = account) }
                }.onFailure { e ->
                    state.update { it.copy(importing = false, error = "Could not import the wallet: ${e.message ?: "unknown error"}.") }
                }
            }
        }

        fun dismissError() {
            state.update { it.copy(error = null) }
        }
    }
