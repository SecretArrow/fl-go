package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.ai.AiClient
import com.secretarrow.flgo.core.ai.AiEmptyAnswerException
import com.secretarrow.flgo.core.crypto.CryptoVault
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderType
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.data.model.ChatSession
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.core.net.FlHttp
import com.secretarrow.flgo.testing.FakeAirdropRepository
import com.secretarrow.flgo.testing.FakeAnnouncementRepository
import com.secretarrow.flgo.testing.FakeCampaignRepository
import com.secretarrow.flgo.testing.FakeChatSessionDao
import com.secretarrow.flgo.testing.FakeCryptoVault
import com.secretarrow.flgo.testing.FakeFaucetRepository
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.FakeStatsRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.newTestDataStore
import com.secretarrow.flgo.testing.testAiProviderConfig
import com.secretarrow.flgo.testing.testFaucetStatusSnapshot
import com.secretarrow.flgo.testing.testTask
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiRepositoryImplTest {
    private lateinit var bridge: FakeFlCoreBridge
    private lateinit var vault: CryptoVault
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var walletRepo: FakeWalletRepository
    private lateinit var airdropRepo: FakeAirdropRepository
    private lateinit var faucetRepo: FakeFaucetRepository
    private lateinit var campaignRepo: FakeCampaignRepository
    private lateinit var statsRepo: FakeStatsRepository
    private lateinit var announcementRepo: FakeAnnouncementRepository
    private lateinit var chatSessionDao: FakeChatSessionDao
    private lateinit var context: Context
    private lateinit var repo: AiRepositoryImpl

    private val json = Json { ignoreUnknownKeys = true }

    /** updatedAt as written in the bundled guide asset — the prompt must mirror the asset, not a pinned date. */
    private fun bundledGuideUpdatedAt(): String {
        val text =
            context
                .assets
                .open("guide.json")
                .bufferedReader()
                .use { it.readText() }
        return Regex("\"updatedAt\"\\s*:\\s*\"([^\"]+)\"").find(text)!!.groupValues[1]
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        bridge = FakeFlCoreBridge()
        vault = FakeCryptoVault()
        dataStore = newTestDataStore("ai")
        walletRepo = FakeWalletRepository()
        airdropRepo = FakeAirdropRepository()
        faucetRepo = FakeFaucetRepository()
        campaignRepo = FakeCampaignRepository()
        statsRepo = FakeStatsRepository()
        announcementRepo = FakeAnnouncementRepository()
        chatSessionDao = FakeChatSessionDao()
        repo =
            AiRepositoryImpl(
                bridge,
                vault,
                dataStore,
                chatSessionDao,
                walletRepo,
                airdropRepo,
                faucetRepo,
                campaignRepo,
                statsRepo,
                announcementRepo,
                context,
            )

        // The system prompt is built from the fake task progress and the real bundled guide.
        airdropRepo.tasksFlow.value = listOf(testTask(id = "t1"), testTask(id = "t2"))
        airdropRepo.progressFlow.value = mapOf("t1" to TaskState(taskId = "t1", done = true))
    }

    @Test
    fun `saveConfig stores the api key encrypted, never in plain text`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1", apiKey = "sk-super-secret-key"))

            val raw = dataStore.data.first()[AiRepoKeys.CONFIGS]!!
            // The wrapper is JSON-escaped inside the config list, so the quotes
            // around "enc" appear as \" — match the field name loosely.
            assertTrue(raw.contains("enc"))
            assertFalse(raw.contains("sk-super-secret-key"))
        }

    @Test
    fun `configs flow returns the decrypted api key`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1", apiKey = "sk-super-secret-key"))

            val configs = repo.configs.first()
            assertEquals(1, configs.size)
            assertEquals("sk-super-secret-key", configs.single().apiKey)
        }

    @Test
    fun `the first saved config becomes the active one`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))

            assertEquals("cfg-1", repo.activeConfig.first()?.id)
            assertEquals("cfg-1", dataStore.data.first()[AiRepoKeys.ACTIVE_CONFIG])
        }

    @Test
    fun `saving the same id replaces the config instead of duplicating it`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1", model = "old-model"))
            repo.saveConfig(testAiProviderConfig(id = "cfg-1", model = "new-model"))

            val configs = repo.configs.first()
            assertEquals(1, configs.size)
            assertEquals("new-model", configs.single().model)
        }

    @Test
    fun `deleting the active config clears the active selection`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))
            repo.deleteConfig("cfg-1")

            assertNull(repo.activeConfig.first())
            assertNull(dataStore.data.first()[AiRepoKeys.ACTIVE_CONFIG])
            assertTrue(repo.configs.first().isEmpty())
        }

    @Test
    fun `setActiveConfig null clears the active id`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))
            repo.setActiveConfig("cfg-1")

            repo.setActiveConfig(null)

            assertNull(repo.activeConfig.first())
        }

    @Test
    fun `newSession creates a chat and deleteSession removes it`() =
        runTest {
            val session = repo.newSession()

            assertEquals("New chat", session.title)
            assertEquals(listOf(session.id), repo.sessions.first().map { it.id })

            repo.deleteSession(session.id)
            assertTrue(repo.sessions.first().isEmpty())
        }

    @Test
    fun `send fails without a configured provider`() =
        runTest {
            val session = repo.newSession()

            try {
                repo.send(session.id, "hello")
                error("expected IllegalStateException")
            } catch (expected: IllegalStateException) {
                assertEquals("No AI provider configured", expected.message)
            }
        }

    @Test
    fun `send fails for an unknown session`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))

            try {
                repo.send("missing-session", "hello")
                error("expected IllegalStateException")
            } catch (expected: IllegalStateException) {
                assertEquals("Chat session not found", expected.message)
            }
        }

    @Test
    fun `send builds the FL Assistant system prompt and appends the user message`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))
            val session = repo.newSession()

            val updated = repo.send(session.id, "hello")

            // Exactly one core call with [System prompt, User message].
            assertEquals(1, bridge.aiChatCalls.size)
            val (_, messages) = bridge.aiChatCalls.single()
            assertEquals(2, messages.size)
            assertEquals(AiRole.System, messages.first().role)
            val systemPrompt = messages.first().content
            assertTrue(systemPrompt.contains("You are FL Assistant"))
            assertTrue(systemPrompt.contains("(Guide updated ${bundledGuideUpdatedAt()})"))
            assertTrue(systemPrompt.contains("User progress: 1 of 2 airdrop tasks done."))
            assertEquals(AiRole.User, messages.last().role)
            assertEquals("hello", messages.last().content)
            // The returned session is the visible chat: user + assistant, no system turn.
            assertEquals(listOf(AiRole.User, AiRole.Assistant), updated.messages.map { it.role })
            assertEquals("hello", updated.title)
            assertTrue(
                updated.messages
                    .last()
                    .content
                    .isNotEmpty(),
            )
        }

    @Test
    fun `send keeps prior history, filters system turns and keeps the session title`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))
            val session =
                ChatSession(
                    id = "seeded-session",
                    title = "New chat",
                    createdAt = 0L,
                    messages =
                        listOf(
                            AiMessage(role = AiRole.System, content = "stale system prompt"),
                            AiMessage(role = AiRole.User, content = "q1"),
                            AiMessage(role = AiRole.Assistant, content = "a1"),
                        ),
                )
            chatSessionDao.upsert(
                com.secretarrow.flgo.core.data.db.ChatSessionEntity(
                    id = "seeded-session",
                    title = session.title,
                    createdAt = session.createdAt,
                    messagesJson = json.encodeToString(session.messages),
                ),
            )

            val updated = repo.send("seeded-session", "q2")

            val (_, messages) = bridge.aiChatCalls.single()
            assertEquals(
                listOf(AiRole.System, AiRole.User, AiRole.Assistant, AiRole.User),
                messages.map { it.role },
            )
            assertEquals("q1", messages[1].content)
            assertEquals("New chat", updated.title) // history was not empty, title unchanged
        }

    @Test
    fun `stored api key that is not base64 fails with a clear message`() =
        runTest {
            val config = testAiProviderConfig(id = "cfg-1", apiKey = "{\"enc\":\"this is not base64!!!\"}")
            dataStore.edit { prefs -> prefs[AiRepoKeys.CONFIGS] = json.encodeToString(listOf(config)) }

            try {
                repo.configs.first()
                error("expected FlCoreException")
            } catch (expected: FlCoreException) {
                assertEquals("Stored AI API key is malformed. Re-enter it in Settings.", expected.message)
            }
        }

    @Test
    fun `stored api key that no longer decrypts fails with a clear message`() =
        runTest {
            val config = testAiProviderConfig(id = "cfg-1", apiKey = "{\"enc\":\"QUFBQQ==\"}") // valid base64, not a vault blob
            dataStore.edit { prefs -> prefs[AiRepoKeys.CONFIGS] = json.encodeToString(listOf(config)) }

            try {
                repo.configs.first()
                error("expected FlCoreException")
            } catch (expected: FlCoreException) {
                assertEquals("Stored AI API key could not be decrypted. Re-enter it in Settings.", expected.message)
            }
        }

    @Test
    fun `testConfig asks the core for the model list`() =
        runTest {
            val config = testAiProviderConfig(id = "cfg-1")
            assertTrue(repo.testConfig(config))

            bridge.aiModelsResult = emptyList()
            assertFalse(repo.testConfig(config))
            assertEquals(listOf(config, config), bridge.aiModelsCalls)
        }

    @Test
    fun `send runs one tool round then persists the final answer`() =
        runTest {
            val server = MockWebServer()
            server.start()
            server.enqueue(ok(assistantToolCallResponse("call-1", "get_faucet_status")))
            server.enqueue(ok(assistantTextResponse("The faucet is funded and grants 1 FLOP.")))
            faucetRepo.statusFlow.value = testFaucetStatusSnapshot()
            try {
                val toolsRepo = repoWithToolClient(server)
                toolsRepo.saveConfig(toolConfig(server))
                val session = toolsRepo.newSession()

                val updated = toolsRepo.send(session.id, "How is the faucet?")

                assertEquals(listOf(AiRole.User, AiRole.Assistant), updated.messages.map { it.role })
                assertEquals("The faucet is funded and grants 1 FLOP.", updated.messages.last().content)
                assertEquals(2, server.requestCount)
                val first = server.takeRequest().body!!.utf8()
                assertTrue(first.contains("\"tool_choice\":\"auto\""))
                assertTrue(first.contains("get_faucet_status"))
                val second = server.takeRequest().body!!.utf8()
                assertTrue(second.contains("\"role\":\"tool\""))
                assertTrue(second.contains("\"tool_call_id\":\"call-1\""))
                assertTrue(toolMessageContent(second).contains("\"status\":\"ok\"")) // the tool result fed back
                assertTrue(faucetRepo.claimCalls.isEmpty()) // read-only: nothing was claimed
            } finally {
                server.close()
            }
        }

    @Test
    fun `a provider that rejects tools retries once without tools and notes it`() =
        runTest {
            val server = MockWebServer()
            server.start()
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(400)
                    .body("""{"error":"unknown parameter: tools"}""")
                    .build(),
            )
            try {
                val toolsRepo = repoWithToolClient(server)
                toolsRepo.saveConfig(toolConfig(server))
                val session = toolsRepo.newSession()

                val updated = toolsRepo.send(session.id, "hello")

                assertEquals(
                    "This model does not support tools — answering from context only.\n\ntest answer",
                    updated.messages.last().content,
                )
                assertEquals(1, server.requestCount) // only the rejected tools call hit the wire
                assertEquals(1, bridge.aiChatCalls.size) // the retry used the plain bridge path
                val (_, messages) = bridge.aiChatCalls.single()
                assertEquals(listOf(AiRole.System, AiRole.User), messages.map { it.role })
            } finally {
                server.close()
            }
        }

    @Test
    fun `the tool loop stops after three iterations when the model keeps requesting tools`() =
        runTest {
            val server = MockWebServer()
            server.start()
            repeat(3) { index -> server.enqueue(ok(assistantToolCallResponse("call-$index", "get_faucet_status"))) }
            faucetRepo.statusFlow.value = testFaucetStatusSnapshot()
            try {
                val toolsRepo = repoWithToolClient(server)
                toolsRepo.saveConfig(toolConfig(server))
                val session = toolsRepo.newSession()

                val updated = toolsRepo.send(session.id, "keep going")

                assertEquals(3, server.requestCount) // hard cap: three chat calls, no fourth
                assertEquals(
                    "I stopped after 3 rounds of tool lookups. Ask a follow-up question and I will continue from there.",
                    updated.messages.last().content,
                )
                server.takeRequest() // round 1
                val second = server.takeRequest().body!!.utf8()
                assertTrue(second.contains("\"role\":\"tool\"")) // round 1 results fed back
                val third = server.takeRequest().body!!.utf8()
                assertTrue(third.contains("\"role\":\"tool\"")) // round 2 results fed back
            } finally {
                server.close()
            }
        }

    @Test
    fun `reasoning_content answers when the model returns null content`() =
        runTest {
            val server = MockWebServer()
            server.start()
            server.enqueue(
                ok(
                    """
                    {"model":"deepseek-r1","choices":[{"message":{"role":"assistant","content":null,
                    "reasoning_content":"The faucet grants 1 FLOP per claim."}}]}
                    """.trimIndent(),
                ),
            )
            faucetRepo.statusFlow.value = testFaucetStatusSnapshot()
            try {
                val toolsRepo = repoWithToolClient(server)
                toolsRepo.saveConfig(toolConfig(server))
                val session = toolsRepo.newSession()

                val updated = toolsRepo.send(session.id, "How much does the faucet grant?")

                // The reasoning text becomes the answer instead of an empty bubble.
                assertEquals("The faucet grants 1 FLOP per claim.", updated.messages.last().content)
                assertEquals(1, server.requestCount)
            } finally {
                server.close()
            }
        }

    @Test
    fun `a blank final answer fails typed and keeps only the user message`() =
        runTest {
            val server = MockWebServer()
            server.start()
            server.enqueue(ok("""{"model":"m","choices":[{"message":{"role":"assistant","content":null}}]}"""))
            try {
                val toolsRepo = repoWithToolClient(server)
                toolsRepo.saveConfig(toolConfig(server))
                val session = toolsRepo.newSession()

                try {
                    toolsRepo.send(session.id, "hello")
                    error("expected AiEmptyAnswerException")
                } catch (expected: AiEmptyAnswerException) {
                    assertTrue(expected.message.orEmpty().contains("empty answer"))
                }

                // The user turn was persisted before the request; no empty
                // assistant message was persisted afterwards.
                val stored = chatSessionDao.get(session.id)!!
                val messages = json.decodeFromString<List<AiMessage>>(stored.messagesJson)
                assertEquals(listOf(AiRole.User), messages.map { it.role })
                assertEquals("hello", messages.single().content)
            } finally {
                server.close()
            }
        }

    @Test
    fun `a tool call without an id is synthesized and still executes`() =
        runTest {
            val server = MockWebServer()
            server.start()
            server.enqueue(
                ok(
                    """
                    {"model":"test-model","choices":[{"message":{"role":"assistant","content":null,
                    "tool_calls":[{"type":"function","function":{"name":"get_faucet_status","arguments":"{}"}}]}}]}
                    """.trimIndent(),
                ),
            )
            server.enqueue(ok(assistantTextResponse("The faucet is open.")))
            faucetRepo.statusFlow.value = testFaucetStatusSnapshot()
            try {
                val toolsRepo = repoWithToolClient(server)
                toolsRepo.saveConfig(toolConfig(server))
                val session = toolsRepo.newSession()

                val updated = toolsRepo.send(session.id, "faucet?")

                assertEquals("The faucet is open.", updated.messages.last().content)
                assertEquals(2, server.requestCount)
                server.takeRequest() // the tool-call round
                val second = server.takeRequest().body!!.utf8()
                assertTrue(second.contains("\"tool_call_id\":\"call_0\""))
                assertTrue(toolMessageContent(second).contains("\"status\":\"ok\"")) // the tool ran despite the missing id
            } finally {
                server.close()
            }
        }

    @Test
    fun `a non-tool rejection propagates instead of degrading to tool-less chat`() =
        runTest {
            val server = MockWebServer()
            server.start()
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(400)
                    .body("""{"error":"this model's maximum context length is exceeded"}""")
                    .build(),
            )
            try {
                val toolsRepo = repoWithToolClient(server)
                toolsRepo.saveConfig(toolConfig(server))
                val session = toolsRepo.newSession()

                try {
                    toolsRepo.send(session.id, "hello")
                    error("expected IllegalStateException")
                } catch (expected: IllegalStateException) {
                    assertTrue(expected.message.orEmpty().contains("maximum context length"))
                }
                assertEquals(1, server.requestCount) // no silent tool-less retry
                assertTrue(bridge.aiChatCalls.isEmpty()) // the real error was not masked
            } finally {
                server.close()
            }
        }

    @Test
    fun `the resent transcript is capped, keeping the newest turn and system prompt`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))
            val big = "x".repeat(20_000)
            val session =
                ChatSession(
                    id = "long-session",
                    title = "New chat",
                    createdAt = 0L,
                    messages =
                        listOf(
                            AiMessage(role = AiRole.User, content = "old question " + big),
                            AiMessage(role = AiRole.Assistant, content = "old answer " + big),
                            AiMessage(role = AiRole.User, content = "recent question " + big),
                            AiMessage(role = AiRole.Assistant, content = "recent answer " + big),
                        ),
                )
            chatSessionDao.upsert(
                com.secretarrow.flgo.core.data.db.ChatSessionEntity(
                    id = session.id,
                    title = session.title,
                    createdAt = session.createdAt,
                    messagesJson = json.encodeToString(session.messages),
                ),
            )

            repo.send("long-session", "newest question")

            val (_, messages) = bridge.aiChatCalls.single()
            assertEquals(AiRole.System, messages.first().role)
            assertTrue(messages.first().content.contains("You are FL Assistant"))
            assertEquals(AiRole.User, messages.last().role)
            assertEquals("newest question", messages.last().content)
            // 4 x ~20k chars exceed the 24k budget: only the newest history turn fits.
            assertEquals(listOf(AiRole.System, AiRole.Assistant, AiRole.User), messages.map { it.role })
            assertTrue(messages[1].content.startsWith("recent answer"))
            assertTrue(messages.none { it.content.contains("old question") })
            assertTrue(messages.none { it.content.contains("recent question") })
        }

    @Test
    fun `capTranscript keeps the newest turn even when it alone exceeds the budget`() {
        val oldest = AiMessage(role = AiRole.User, content = "a".repeat(30_000))
        val newest = AiMessage(role = AiRole.Assistant, content = "b".repeat(30_000))

        assertEquals(listOf(newest), AiRepositoryImpl.capTranscript(listOf(oldest, newest)))
        val small = listOf(oldest.copy(content = "short"), newest.copy(content = "tiny"))
        assertEquals(small, AiRepositoryImpl.capTranscript(small)) // under budget: unchanged
    }

    @Test
    fun `the system prompt uses the cached faucet snapshot without a bridge call`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))
            faucetRepo.statusFlow.value = testFaucetStatusSnapshot(status = "ok")
            val session = repo.newSession()

            repo.send(session.id, "hello")

            assertTrue(bridge.faucetStatusCalls.isEmpty()) // no blocking network call per send
            val (_, messages) = bridge.aiChatCalls.single()
            assertTrue(
                messages.first().content.contains(
                    "Faucet: ok; grant 1 FLOP, refill 10 FLOP, daily cap 4/500 FLOP used, " +
                        "minimum refill spend 0.5 FLOP, cooldown 86400 seconds.",
                ),
            )
        }

    @Test
    fun `the system prompt falls back to the bridge faucet status when nothing is cached`() =
        runTest {
            repo.saveConfig(testAiProviderConfig(id = "cfg-1"))
            val session = repo.newSession()

            repo.send(session.id, "hello")

            assertEquals(1, bridge.faucetStatusCalls.size)
            val (_, messages) = bridge.aiChatCalls.single()
            assertTrue(messages.first().content.contains("Faucet: running; grant 10 FLOP"))
        }

    /**
     * The repo under test with a real [AiClient] (tool loop active). The [ignored]
     * server argument is deliberately unused: the client reads its base URL from
     * the provider config the caller saves via [toolConfig].
     */
    private fun repoWithToolClient(ignored: MockWebServer): AiRepositoryImpl =
        AiRepositoryImpl(
            bridge,
            vault,
            dataStore,
            chatSessionDao,
            walletRepo,
            airdropRepo,
            faucetRepo,
            campaignRepo,
            statsRepo,
            announcementRepo,
            context,
            AiClient(FlHttp()),
        )

    private fun toolConfig(server: MockWebServer) =
        testAiProviderConfig(id = "cfg-tools").copy(
            type = AiProviderType.Custom,
            baseUrl = server.url("/v1").toString(),
        )

    /** Content of the first tool message inside a recorded request body. */
    private fun toolMessageContent(requestBody: String): String {
        val messages = (json.parseToJsonElement(requestBody).jsonObject["messages"] as? JsonArray).orEmpty()
        return messages
            .filterIsInstance<JsonObject>()
            .first { (it["role"] as? JsonPrimitive)?.content == "tool" }
            .let { (it["content"] as? JsonPrimitive)?.content.orEmpty() }
    }

    private fun ok(body: String): MockResponse =
        MockResponse
            .Builder()
            .code(200)
            .body(body)
            .build()

    private fun assistantToolCallResponse(
        callId: String,
        toolName: String,
    ): String =
        """
        {"model":"test-model","choices":[{"message":{"role":"assistant","content":null,
        "tool_calls":[{"id":"$callId","type":"function","function":{"name":"$toolName","arguments":"{}"}}]}}]}
        """.trimIndent()

    private fun assistantTextResponse(content: String): String = """{"model":"test-model","choices":[{"message":{"role":"assistant","content":"$content"}}]}"""
}
