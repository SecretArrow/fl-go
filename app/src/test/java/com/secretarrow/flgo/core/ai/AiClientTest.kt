package com.secretarrow.flgo.core.ai

import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiProviderType
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.net.FlHttp
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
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
            org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                client.parseChatResponse("""{"model":"m","choices":[]}""")
            }
        assertTrue(error.message.orEmpty().contains("no choices"))
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            client.parseChatResponse("not json")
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
                org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                    client.chat(config.copy(baseUrl = server.url("/v1").toString()), listOf(AiMessage(AiRole.User, "hi")))
                }
            assertTrue(error.message.orEmpty().contains("HTTP 401"))
        } finally {
            server.close()
        }
    }
}
