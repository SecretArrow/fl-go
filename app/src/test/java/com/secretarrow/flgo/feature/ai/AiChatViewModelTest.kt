package com.secretarrow.flgo.feature.ai

import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.data.model.ChatSession
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.core.data.repo.AiRepository
import com.secretarrow.flgo.testing.FakeAiRepository
import com.secretarrow.flgo.testing.FakeAirdropRepository
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.MainDispatcherRule
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testAiProviderConfig
import com.secretarrow.flgo.testing.testBalance
import com.secretarrow.flgo.testing.testTask
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AiChatViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val aiRepo = FakeAiRepository()
    private val walletRepo = FakeWalletRepository()
    private val airdropRepo = FakeAirdropRepository()
    private val bridge = FakeFlCoreBridge()

    private fun seedProgress() {
        airdropRepo.tasksFlow.value = listOf(testTask(id = "t1"), testTask(id = "t2"), testTask(id = "t3"))
        airdropRepo.progressFlow.value = mapOf("t1" to TaskState(taskId = "t1", done = true))
        walletRepo.accountsFlow.value =
            listOf(
                testAccount(id = "acc-1", balance = testBalance(freeFlop = "12.5")),
            )
        walletRepo.activeIdFlow.value = "acc-1"
    }

    @Test
    fun `the context summary combines task progress, address and balance`() =
        runTest {
            seedProgress()
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()

            assertEquals("1/3 airdrop tasks done · 5Grwma…CdEfGh · 12.5 FLOP", vm.uiState.value.contextSummary)
        }

    @Test
    fun `context summary omits the wallet part when none exists`() =
        runTest {
            airdropRepo.tasksFlow.value = listOf(testTask(id = "t1"))
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()

            assertEquals("0/1 airdrop tasks done", vm.uiState.value.contextSummary)
        }

    @Test
    fun `an active provider readies the chat and lists available models`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1", model = "old-model")
            bridge.aiModelsResult = listOf("model-a", "model-b")
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            val state = vm.uiState.value

            assertTrue(state.providerReady)
            assertEquals("old-model", state.selectedModel)
            assertEquals(listOf("model-a", "model-b"), state.availableModels)
            assertNull(state.connectionWarning)
        }

    @Test
    fun `a failing connection check sets a warning instead of failing`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1")
            bridge.aiModelsError = IOException("upstream down")
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            val state = vm.uiState.value

            assertEquals("AI connection check failed: upstream down", state.connectionWarning)
            assertTrue(state.availableModels.isEmpty())
            assertTrue(state.providerReady)
        }

    @Test
    fun `send does nothing without a configured provider`() =
        runTest {
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            vm.send("hello")
            advanceUntilIdle()

            assertTrue(aiRepo.sendCalls.isEmpty())
            assertFalse(vm.uiState.value.sending)
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun `send creates a session when none is active and appends the chat`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1")
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            vm.send("hello")
            advanceUntilIdle()
            val state = vm.uiState.value

            assertEquals(1, aiRepo.sendCalls.size)
            assertEquals(
                "hello" to "hello",
                aiRepo.sendCalls
                    .single()
                    .second
                    .let { it to it },
            )
            assertFalse(state.sending)
            assertNull(state.error)
            assertEquals(listOf(AiRole.User, AiRole.Assistant), state.messages.map { it.role })
            assertEquals(
                "hello",
                state.sessions
                    .single()
                    .messages
                    .first()
                    .content,
            )
        }

    @Test
    fun `send failure surfaces an inline error`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1")
            aiRepo.sendError = IOException("upstream 500")
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            vm.send("hello")
            advanceUntilIdle()
            val state = vm.uiState.value

            assertFalse(state.sending)
            assertEquals(
                "Message failed: upstream 500. Check your connection and API key, then try again.",
                state.error,
            )
        }

    @Test
    fun `a double tap sends only one message`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1")
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            vm.send("hello")
            vm.send("hello again") // still in flight: the synchronous guard blocks it
            advanceUntilIdle()

            assertEquals(listOf("hello"), aiRepo.sendCalls.map { it.second })
            assertFalse(vm.uiState.value.sending)
        }

    @Test
    fun `stop cancels the in-flight generation and keeps the user message`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1")
            val gate = CompletableDeferred<Unit>()
            val gatedRepo = GatedSendAiRepository(aiRepo, gate)
            aiRepo.sessionsFlow.value =
                listOf(
                    ChatSession(
                        id = "s-a",
                        title = "A",
                        createdAt = 0L,
                    ),
                )
            val vm = AiChatViewModel(gatedRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            vm.send("hello")
            advanceUntilIdle()

            // The user turn is visible while the generation is still in flight.
            assertTrue(vm.uiState.value.sending)
            assertEquals(
                listOf(AiRole.User),
                vm.uiState.value.messages
                    .map { it.role },
            )

            vm.stopGeneration()

            assertFalse(vm.uiState.value.sending)
            assertEquals("Generation stopped.", vm.uiState.value.error)
            assertEquals(
                listOf(AiRole.User),
                vm.uiState.value.messages
                    .map { it.role },
            )

            // Release the gate: the cancelled coroutine unwinds without extra state.
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                listOf(AiRole.User),
                vm.uiState.value.messages
                    .map { it.role },
            )
            assertTrue(
                aiRepo.sessionsFlow.value
                    .single()
                    .messages
                    .isEmpty(),
            )
        }

    @Test
    fun `stop without an in-flight send does not change the state`() =
        runTest {
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            vm.stopGeneration()

            assertFalse(vm.uiState.value.sending)
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun `a provider config fixed after a failed read is picked up again`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1", model = "fixed-model")
            bridge.aiModelsResult = listOf("model-a")
            val vm = AiChatViewModel(FlakyConfigAiRepository(aiRepo, 2), walletRepo, airdropRepo, bridge)

            advanceUntilIdle()

            // retryWhen resubscribed after the capped backoff and observed the fix
            // (the old catch-terminated collector stayed providerReady = false forever).
            assertTrue(vm.uiState.value.providerReady)
            assertEquals("fixed-model", vm.uiState.value.selectedModel)
            assertNull(vm.uiState.value.connectionWarning)
        }

    @Test
    fun `selectSession switches the visible messages`() =
        runTest {
            val sessionA =
                com.secretarrow.flgo.core.data.model.ChatSession(
                    id = "s-a",
                    title = "A",
                    createdAt = 0L,
                    messages = listOf(AiMessage(role = AiRole.User, content = "a1")),
                )
            val sessionB =
                com.secretarrow.flgo.core.data.model.ChatSession(
                    id = "s-b",
                    title = "B",
                    createdAt = 1L,
                    messages = listOf(AiMessage(role = AiRole.User, content = "b1")),
                )
            aiRepo.sessionsFlow.value = listOf(sessionA, sessionB)
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            // Newest session wins the initial selection.
            assertEquals("s-b", vm.uiState.value.activeSessionId)

            vm.selectSession("s-a")

            assertEquals("s-a", vm.uiState.value.activeSessionId)
            assertEquals(
                listOf("a1"),
                vm.uiState.value.messages
                    .map { it.content },
            )
        }

    @Test
    fun `deleteSession clears the selection when the active one goes away`() =
        runTest {
            val session =
                com.secretarrow.flgo.core.data.model.ChatSession(
                    id = "s-a",
                    title = "A",
                    createdAt = 0L,
                    messages = listOf(AiMessage(role = AiRole.User, content = "a1")),
                )
            aiRepo.sessionsFlow.value = listOf(session)
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            assertEquals("s-a", vm.uiState.value.activeSessionId)

            vm.deleteSession("s-a")
            advanceUntilIdle()

            assertNull(vm.uiState.value.activeSessionId)
            assertTrue(
                vm.uiState.value.messages
                    .isEmpty(),
            )
        }

    @Test
    fun `selectModel persists a different model on the active provider`() =
        runTest {
            aiRepo.activeConfigFlow.value = testAiProviderConfig(id = "cfg-1", model = "old-model")
            val vm = AiChatViewModel(aiRepo, walletRepo, airdropRepo, bridge)

            advanceUntilIdle()
            vm.selectModel("new-model")
            advanceUntilIdle()

            assertEquals("new-model", vm.uiState.value.selectedModel)
            assertEquals(listOf("new-model"), aiRepo.saveConfigCalls.map { it.model })
        }
}

/** AiRepository decorator whose send blocks on [gate] until it is completed. */
private class GatedSendAiRepository(
    private val inner: FakeAiRepository,
    private val gate: CompletableDeferred<Unit>,
) : AiRepository by inner {
    override suspend fun send(
        sessionId: String,
        userMessage: String,
    ): ChatSession {
        gate.await()
        return inner.send(sessionId, userMessage)
    }
}

/** AiRepository decorator whose activeConfig flow fails [failuresBeforeSuccess] times. */
private class FlakyConfigAiRepository(
    private val inner: FakeAiRepository,
    private var failuresBeforeSuccess: Int,
) : AiRepository by inner {
    override val activeConfig: Flow<AiProviderConfig?> =
        flow {
            if (failuresBeforeSuccess > 0) {
                failuresBeforeSuccess--
                error("Stored AI API key could not be decrypted. Re-enter it in Settings.")
            }
            emitAll(inner.activeConfig)
        }
}
