package com.secretarrow.flgo.feature.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.data.model.ChatSession
import com.secretarrow.flgo.core.data.repo.AiRepository
import com.secretarrow.flgo.core.data.repo.AirdropRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class AiChatViewModel
    @Inject
    constructor(
        private val aiRepo: AiRepository,
        walletRepo: WalletRepository,
        airdropRepo: AirdropRepository,
        private val bridge: FlCoreBridge,
    ) : ViewModel() {
        data class UiState(
            val sessions: List<ChatSession> = emptyList(),
            val activeSessionId: String? = null,
            val messages: List<AiMessage> = emptyList(),
            val sending: Boolean = false,
            val providerReady: Boolean = false,
            val error: String? = null,
            val connectionWarning: String? = null,
            val availableModels: List<String> = emptyList(),
            val selectedModel: String? = null,
            val contextSummary: String? = null,
        )

        private val _uiState = MutableStateFlow(UiState())
        val uiState: StateFlow<UiState> = _uiState.asStateFlow()

        /** In-flight send job; cancelled by [stopGeneration]. */
        private var sendJob: Job? = null

        init {
            viewModelScope.launch {
                aiRepo.sessions.collect { list ->
                    val sorted = list.sortedByDescending { it.createdAt }
                    _uiState.update { state ->
                        val activeId =
                            state.activeSessionId
                                ?.takeIf { id -> sorted.any { it.id == id } }
                                ?: sorted.firstOrNull()?.id
                        state.copy(
                            sessions = sorted,
                            activeSessionId = activeId,
                            messages = sorted.firstOrNull { it.id == activeId }?.messages.orEmpty(),
                        )
                    }
                }
            }
            viewModelScope.launch {
                // Re-wrap the upstream so a failure (e.g. one unreadable stored
                // key) does not terminate the collector permanently: with
                // retryWhen the flow resubscribes after a capped backoff and a
                // key fixed later in Settings is picked up without an app restart.
                flow { emitAll(aiRepo.activeConfig) }
                    .retryWhen { cause, attempt ->
                        _uiState.update {
                            it.copy(
                                providerReady = false,
                                connectionWarning =
                                    cause.message ?: "AI provider configuration could not be read. Fix it in Settings.",
                            )
                        }
                        delay(retryBackoffMillis(attempt))
                        true
                    }.collect { config ->
                        _uiState.update {
                            it.copy(
                                providerReady = config != null,
                                selectedModel = config?.model,
                                availableModels = if (config == null) emptyList() else it.availableModels,
                            )
                        }
                        if (config != null) {
                            testConnection(config)
                        }
                    }
            }
            viewModelScope.launch {
                val tasks = runCatching { airdropRepo.taskWithProgress().first() }.getOrDefault(emptyList())
                val account = runCatching { walletRepo.activeAccount.first() }.getOrNull()
                val done = tasks.count { it.second.done }
                val summary =
                    buildString {
                        append("$done/${tasks.size} airdrop tasks done")
                        account?.let { acc ->
                            append(" · ${AiContext.shortenAddress(acc.address)}")
                            acc.balance?.let { balance -> append(" · ${balance.freeFlop} FLOP") }
                        }
                    }
                _uiState.update { it.copy(contextSummary = summary) }
            }
        }

        /** Sends [text] in the active session, creating one first if needed. */
        fun send(text: String) {
            val trimmed = text.trim()
            val current = _uiState.value
            if (trimmed.isEmpty() || current.sending || !current.providerReady) return
            // The guard is set synchronously so a double-tap cannot launch a
            // second concurrent send while the first coroutine is still starting.
            _uiState.update { it.copy(sending = true, error = null) }
            sendJob =
                viewModelScope.launch {
                    try {
                        val sessionId = current.activeSessionId ?: aiRepo.newSession().id
                        // Optimistic user turn: visible immediately and kept on
                        // failure or cancellation. The repository persists the
                        // turn before the network round-trip as well.
                        _uiState.update { state ->
                            state.copy(messages = state.messages + AiMessage(role = AiRole.User, content = trimmed))
                        }
                        aiRepo.send(sessionId, trimmed)
                        _uiState.update { it.copy(sending = false) }
                    } catch (e: CancellationException) {
                        _uiState.update { it.copy(sending = false, error = GENERATION_STOPPED_MESSAGE) }
                        throw e
                    } catch (e: Exception) {
                        _uiState.update {
                            it.copy(
                                sending = false,
                                error =
                                    "Message failed: ${e.message ?: "unknown error"}. " +
                                        "Check your connection and API key, then try again.",
                            )
                        }
                    }
                }
        }

        /** Cancels the in-flight generation; the already-persisted user turn stays. */
        fun stopGeneration() {
            val job = sendJob ?: return
            sendJob = null
            job.cancel()
            // Reset synchronously too: covers a job cancelled before its body
            // ever ran, where the coroutine's own catch block would not execute.
            _uiState.update { state ->
                if (state.sending) {
                    state.copy(sending = false, error = GENERATION_STOPPED_MESSAGE)
                } else {
                    state
                }
            }
        }

        fun newSession() {
            viewModelScope.launch {
                val session = aiRepo.newSession()
                _uiState.update { it.copy(activeSessionId = session.id, messages = emptyList(), error = null) }
            }
        }

        fun selectSession(id: String) {
            _uiState.update { state ->
                state.copy(
                    activeSessionId = id,
                    messages =
                        state.sessions
                            .firstOrNull { it.id == id }
                            ?.messages
                            .orEmpty(),
                    error = null,
                )
            }
        }

        fun deleteSession(id: String) {
            viewModelScope.launch {
                aiRepo.deleteSession(id)
                _uiState.update { state ->
                    if (state.activeSessionId == id) {
                        state.copy(activeSessionId = null, messages = emptyList())
                    } else {
                        state
                    }
                }
            }
        }

        /** Persists [model] as the active provider's model id. */
        fun selectModel(model: String) {
            viewModelScope.launch {
                _uiState.update { it.copy(selectedModel = model) }
                runCatching {
                    val config = aiRepo.activeConfig.firstOrNull() ?: return@runCatching
                    if (config.model != model) {
                        aiRepo.saveConfig(config.copy(model = model))
                    }
                }
            }
        }

        fun clearError() {
            _uiState.update { it.copy(error = null) }
        }

        private suspend fun testConnection(config: AiProviderConfig) {
            try {
                val models = bridge.aiModels(config)
                _uiState.update { it.copy(availableModels = models, connectionWarning = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        availableModels = emptyList(),
                        connectionWarning = "AI connection check failed: ${e.message ?: "unknown error"}",
                    )
                }
            }
        }

        /** Exponential backoff between re-reads of a failed config flow, capped. */
        private fun retryBackoffMillis(attempt: Long): Long {
            val shift = attempt.coerceAtMost(BACKOFF_MAX_SHIFT).toInt()
            return ((1L shl shift) * BACKOFF_BASE_MILLIS).coerceAtMost(BACKOFF_MAX_MILLIS)
        }

        private companion object {
            /** Shown inline when the user cancels an in-flight generation. */
            const val GENERATION_STOPPED_MESSAGE = "Generation stopped."

            /** Backoff base (2^attempt seconds) for re-reading a failed config flow. */
            const val BACKOFF_BASE_MILLIS = 1_000L

            /** Retry backoff ceiling: a fixed key is re-read at least every 10 s. */
            const val BACKOFF_MAX_MILLIS = 10_000L

            /** Shift cap so the backoff multiplier can never overflow. */
            private const val BACKOFF_MAX_SHIFT = 10L
        }
    }
