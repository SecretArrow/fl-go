package com.secretarrow.flgo.core.ai

import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiProviderType
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.net.FlHttp
import java.io.IOException
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI client: request shape, response parsing, provider presets, failure mapping. */
class AiClientTest {
    private val config =
        AiProviderConfig(
            id = "p1",
            type = AiProviderType.Custom,
            baseUrl = "",
            apiKey = "sk-test",
            model = "test-model",
            temperature = 0.4,
            maxTokens = 2048,
        )

    @Test
    fun `provider presets resolve the verified base URLs`() {
        val client = AiClient(FlHttp())
        assertEquals(
            "https://openrouter.ai/api/v1",
            client.resolveBaseUrl(config.copy(type = AiProviderType.OpenRouter)),
        )
        assertEquals(
            "https://integrate.api.nvidia.com/v1",
            client.resolveBaseUrl(config.copy(type = AiProviderType.NvidiaNim)),
        )
        assertEquals("https://example.com/v1", client.resolveBaseUrl(config.copy(baseUrl = "https://example.com/v1/")))
    }

    @Test
    fun `chat body serializes roles lowercase with the provider parameters`() {
        val client = AiClient(FlHttp())
        val body = client.buildChatBody(config, listOf(AiMessage(AiRole.System, "be brief"), AiMessage(AiRole.User, "hi")))
        val json = body.toString()
        assertTrue(json.contains("\"role\":\"system\""))
        assertTrue(json.contains("\"role\":\"user\""))
        assertTrue(json.contains("\"model\":\"test-model\""))
        assertTrue(json.contains("\"temperature\":0.4"))
        assertTrue(json.contains("\"max_tokens\":2048"))
        assertTrue(json.contains("\"content\":\"hi\""))
    }

    @Test
    fun `chat response parses content model and usage`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseChatResponse(
                """
                {
                  "model": "test-model",
                  "choices": [{"message": {"role": "assistant", "content": "Claim the faucet next."}}],
                  "usage": {"prompt_tokens": 12, "completion_tokens": 34}
                }
                """.trimIndent(),
            )
        assertEquals("Claim the faucet next.", result.content)
        assertEquals("test-model", result.model)
        assertEquals(12, result.promptTokens)
        assertEquals(34, result.completionTokens)
    }

    @Test
    fun `chat response without choices fails clearly`() {
        val client = AiClient(FlHttp())
        val error =
            assertThrows(IllegalStateException::class.java) {
                client.parseChatResponse("""{"model":"m","choices":[]}""")
            }
        assertTrue(error.message.orEmpty().contains("no choices"))
        assertThrows(IllegalStateException::class.java) {
            client.parseChatResponse("not json")
        }
    }

    @Test
    fun `a JSON array content is concatenated from its text parts`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseChatResponse(
                """
                {"model":"m","choices":[{"message":{"role":"assistant","content":[
                  {"type":"text","text":"Hello "},
                  {"type":"text","text":"world"}
                ]}}]}
                """.trimIndent(),
            )
        assertEquals("Hello world", result.content)
    }

    @Test
    fun `tool chat content parts are concatenated too`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseToolChatResponse(
                """
                {"model":"m","choices":[{"message":{"role":"assistant","content":[
                  {"type":"text","text":"Faucet "},
                  {"type":"text","text":"status follows"}
                ]}}]}
                """.trimIndent(),
            )
        assertFalse(result.hasToolCalls)
        assertEquals("Faucet status follows", result.content)
    }

    @Test
    fun `content null falls back to reasoning_content`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseToolChatResponse(
                """
                {"model":"deepseek-r1","choices":[{"message":{"role":"assistant","content":null,
                "reasoning_content":"The faucet grants 1 FLOP."}}]}
                """.trimIndent(),
            )
        assertEquals("", result.content)
        assertEquals("The faucet grants 1 FLOP.", result.reasoning)
    }

    @Test
    fun `reasoning is read as the fallback when reasoning_content is absent`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseToolChatResponse(
                """
                {"model":"qwq","choices":[{"message":{"role":"assistant","content":null,
                "reasoning":"Refill grants 10 FLOP."}}]}
                """.trimIndent(),
            )
        assertEquals("", result.content)
        assertEquals("Refill grants 10 FLOP.", result.reasoning)
    }

    @Test
    fun `plain chat response answers from reasoning_content when content is null`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseChatResponse(
                """
                {"model":"deepseek-r1","choices":[{"message":{"role":"assistant","content":null,
                "reasoning_content":"The answer is 42."}}]}
                """.trimIndent(),
            )
        assertEquals("The answer is 42.", result.content)
    }

    @Test
    fun `tool calls with a missing or null id are synthesized instead of dropped`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseToolChatResponse(
                """
                {"model":"m","choices":[{"message":{"role":"assistant","content":null,
                "tool_calls":[
                  {"type":"function","function":{"name":"get_faucet_status","arguments":"{}"}},
                  {"id":null,"type":"function","function":{"name":"get_claim_history","arguments":"{}"}}
                ]}}]}
                """.trimIndent(),
            )
        assertEquals(listOf("call_0", "call_1"), result.toolCalls.map { it.id })
        assertEquals(listOf("get_faucet_status", "get_claim_history"), result.toolCalls.map { it.name })
        assertEquals(listOf("{}", "{}"), result.toolCalls.map { it.arguments })
    }

    @Test
    fun `blank final content without tool calls fails with a typed error`() {
        val client = AiClient(FlHttp())
        val error =
            assertThrows(AiEmptyAnswerException::class.java) {
                client.parseToolChatResponse("""{"model":"m","choices":[{"message":{"role":"assistant","content":null}}]}""")
            }
        assertTrue(error.message.orEmpty().contains("empty answer"))
        assertThrows(AiEmptyAnswerException::class.java) {
            client.parseChatResponse("""{"model":"m","choices":[{"message":{"role":"assistant","content":""}}]}""")
        }
    }

    @Test
    fun `chat POSTs are not retried on transport failures`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DISCONNECT_AT_START).build())
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"choices":[{"message":{"content":"ok"}}]}""")
                .build(),
        )
        try {
            val client = AiClient(FlHttp())
            assertThrows(IOException::class.java) {
                client.chat(config.copy(baseUrl = server.url("/v1").toString()), listOf(AiMessage(AiRole.User, "hi")))
            }
            // One attempt only: a re-sent generation would spend the tokens twice.
            assertEquals(1, server.requestCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun `models GET keeps the transport retry`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DISCONNECT_AT_START).build())
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"data":[{"id":"model-a"}]}""")
                .build(),
        )
        try {
            val client = AiClient(FlHttp())
            val models = client.models(config.copy(baseUrl = server.url("/v1").toString()))
            assertEquals(listOf("model-a"), models)
            assertEquals(2, server.requestCount) // the GET was retried once
        } finally {
            server.close()
        }
    }

    @Test
    fun `models response parses ids and skips empties`() {
        val client = AiClient(FlHttp())
        val models =
            client.parseModelsResponse(
                """{"data":[{"id":"model-a"},{"id":""},{"id":"model-b"},{"nope":1}]}""",
            )
        assertEquals(listOf("model-a", "model-b"), models)
    }

    @Test
    fun `full chat call over the wire sends the bearer token and parses the answer`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"model":"test-model","choices":[{"message":{"role":"assistant","content":"ok"}}]}""")
                .build(),
        )
        try {
            val client = AiClient(FlHttp())
            val result =
                client.chat(config.copy(baseUrl = server.url("/v1").toString()), listOf(AiMessage(AiRole.User, "hi")))
            assertEquals("ok", result.content)
            val recorded = server.takeRequest()
            assertEquals("Bearer sk-test", recorded.headers["Authorization"])
            assertTrue(recorded.url.encodedPath.endsWith("/v1/chat/completions"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `OpenRouter requests carry the app attribution headers`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"choices":[{"message":{"content":"x"}}]}""")
                .build(),
        )
        try {
            val client = AiClient(FlHttp(), openRouterBaseUrl = server.url("/v1").toString())
            client.chat(
                config.copy(type = AiProviderType.OpenRouter),
                listOf(AiMessage(AiRole.User, "hi")),
            )
            val recorded = server.takeRequest()
            assertEquals("https://github.com/SecretArrow/fl-go", recorded.headers["HTTP-Referer"])
            assertEquals("FL Toolkit", recorded.headers["X-Title"])
        } finally {
            server.close()
        }
    }

    @Test
    fun `HTTP failures map to a clear error message`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(401)
                .body("""{"error":"bad key"}""")
                .build(),
        )
        try {
            val client = AiClient(FlHttp())
            val error =
                assertThrows(IllegalStateException::class.java) {
                    client.chat(config.copy(baseUrl = server.url("/v1").toString()), listOf(AiMessage(AiRole.User, "hi")))
                }
            assertTrue(error.message.orEmpty().contains("HTTP 401"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `tool chat body includes the tools array and tool_choice auto when provided`() {
        val client = AiClient(FlHttp())
        val body =
            client.buildToolChatBody(
                config,
                listOf(
                    ToolLoopMessage.Plain(AiRole.System, "sys"),
                    ToolLoopMessage.Plain(AiRole.User, "hi"),
                    ToolLoopMessage.AssistantToolCalls(
                        "",
                        listOf(AiToolCall(id = "call-1", name = "get_faucet_status", arguments = "{}")),
                    ),
                    ToolLoopMessage.ToolResult(toolCallId = "call-1", content = """{"status":"ok"}"""),
                ),
                assistantToolSpecs(),
            )
        val json = body.toString()
        assertTrue(json.contains("\"tool_choice\":\"auto\""))
        assertTrue(json.contains("\"tools\":[{\"type\":\"function\""))
        assertTrue(json.contains("\"name\":\"prepare_faucet_claim\""))
        assertTrue(json.contains("\"tool_calls\":[{\"id\":\"call-1\""))
        assertTrue(json.contains("\"type\":\"function\",\"function\":{\"name\":\"get_faucet_status\",\"arguments\":\"{}\"}"))
        assertTrue(json.contains("\"role\":\"tool\""))
        assertTrue(json.contains("\"tool_call_id\":\"call-1\""))
        assertTrue(json.contains("\"content\":null"))
    }

    @Test
    fun `tool chat body without tool specs keeps the plain shape`() {
        val client = AiClient(FlHttp())
        val body =
            client.buildToolChatBody(
                config,
                listOf(ToolLoopMessage.Plain(AiRole.User, "hi")),
                emptyList(),
            )
        val json = body.toString()
        assertTrue(json.contains("\"role\":\"user\""))
        assertFalse(json.contains("\"tools\""))
        assertFalse(json.contains("tool_choice"))
    }

    @Test
    fun `tool chat response parses tool calls with id name and arguments`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseToolChatResponse(
                """
                {
                  "model": "test-model",
                  "choices": [{
                    "message": {
                      "role": "assistant",
                      "content": null,
                      "tool_calls": [
                        {"id": "call-1", "type": "function", "function": {"name": "get_faucet_status", "arguments": "{}"}},
                        {"id": "call-2", "type": "function",
                         "function": {"name": "prepare_faucet_claim", "arguments": "{\"accountId\":\"a-1\"}"}},
                        {"malformed": true}
                      ]
                    }
                  }],
                  "usage": {"prompt_tokens": 7, "completion_tokens": 3}
                }
                """.trimIndent(),
            )
        assertTrue(result.hasToolCalls)
        assertEquals("", result.content)
        assertEquals("test-model", result.model)
        assertEquals(7, result.promptTokens)
        assertEquals(3, result.completionTokens)
        assertEquals(
            listOf(
                AiToolCall("call-1", "get_faucet_status", "{}"),
                AiToolCall("call-2", "prepare_faucet_claim", """{"accountId":"a-1"}"""),
            ),
            result.toolCalls,
        )
    }

    @Test
    fun `tool chat response without tool calls keeps the plain shape`() {
        val client = AiClient(FlHttp())
        val result =
            client.parseToolChatResponse(
                """{"model":"test-model","choices":[{"message":{"role":"assistant","content":"plain answer"}}]}""",
            )
        assertFalse(result.hasToolCalls)
        assertTrue(result.toolCalls.isEmpty())
        assertEquals("plain answer", result.content)
    }

    @Test
    fun `full tool chat call sends tools and parses the tool calls`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body(
                    """
                    {"model":"test-model","choices":[{"message":{"role":"assistant","content":null,
                    "tool_calls":[{"id":"call-1","type":"function","function":{"name":"get_faucet_status","arguments":"{}"}}]}}]}
                    """.trimIndent(),
                ).build(),
        )
        try {
            val client = AiClient(FlHttp())
            val result =
                client.chatWithTools(
                    config.copy(baseUrl = server.url("/v1").toString()),
                    listOf(ToolLoopMessage.Plain(AiRole.User, "faucet?")),
                    assistantToolSpecs(),
                )
            assertEquals(1, result.toolCalls.size)
            assertEquals("call-1", result.toolCalls.single().id)
            assertEquals("get_faucet_status", result.toolCalls.single().name)
            val sent = server.takeRequest().body!!.utf8()
            assertTrue(sent.contains("\"tool_choice\":\"auto\""))
            assertTrue(sent.contains("\"tools\":["))
            assertTrue(sent.contains("\"name\":\"prepare_faucet_claim\""))
        } finally {
            server.close()
        }
    }

    @Test
    fun `tool chat HTTP failures map to the same clear error`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(400)
                .body("""{"error":"tools is not supported"}""")
                .build(),
        )
        try {
            val client = AiClient(FlHttp())
            val error =
                assertThrows(IllegalStateException::class.java) {
                    client.chatWithTools(
                        config.copy(baseUrl = server.url("/v1").toString()),
                        listOf(ToolLoopMessage.Plain(AiRole.User, "hi")),
                        assistantToolSpecs(),
                    )
                }
            assertTrue(error.message.orEmpty().contains("HTTP 400"))
        } finally {
            server.close()
        }
    }
}
