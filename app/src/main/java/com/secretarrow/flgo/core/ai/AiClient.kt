package com.secretarrow.flgo.core.ai

import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.chain.longOrNull
import com.secretarrow.flgo.core.chain.str
import com.secretarrow.flgo.core.data.model.AiChatResult
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiProviderType
import com.secretarrow.flgo.core.net.FlHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * OpenAI-compatible chat client (OpenRouter, NVIDIA NIM, custom providers) —
 * port of core/src/ai.rs.
 *
 * - `POST {base}/chat/completions` with
 *   `{"model":…,"messages":[{"role":…,"content":…}],"temperature":…,"max_tokens":…}`
 * - `GET {base}/models` → `{"data":[{"id":…}]}` (model picker + connection test)
 * - auth: `Authorization: Bearer <key>`; OpenRouter additionally gets
 *   `HTTP-Referer` and `X-Title` headers.
 *
 * The wire format needs lowercase roles ("user"/"assistant"/"system"); the
 * app model enum serializes as capitalized names, so the mapping happens here.
 */
class AiClient(
    private val http: FlHttp,
    private val openRouterBaseUrl: String = FlConstants.AI_OPENROUTER_BASE,
    private val nimBaseUrl: String = FlConstants.AI_NIM_BASE,
) {
    /** POST {base}/chat/completions with the provider preset applied. */
    fun chat(
        config: AiProviderConfig,
        messages: List<AiMessage>,
    ): AiChatResult {
        require(messages.isNotEmpty()) { "messages must not be empty" }
        require(config.model.isNotEmpty()) { "provider config is missing a model" }
        val base = resolveBaseUrl(config)
        require(base.isNotEmpty()) { "provider config is missing a base URL" }
        val url = "$base/chat/completions"
        val body = buildChatBody(config, messages)
        val response =
            http.postJson(
                url,
                Json.encodeToString(JsonObject.serializer(), body),
                bearerToken = config.apiKey,
                extraHeaders =
                    if (config.type == AiProviderType.OpenRouter) {
                        mapOf(
                            "HTTP-Referer" to "https://github.com/SecretArrow/fl-go",
                            "X-Title" to "FL Toolkit",
                        )
                    } else {
                        emptyMap()
                    },
            )
        if (!response.isSuccessful) {
            error("chat request failed: HTTP ${response.code}: ${response.body.take(300)}")
        }
        return parseChatResponse(response.body)
    }

    /** GET {base}/models — used both for the model picker and as a connection test. */
    fun models(config: AiProviderConfig): List<String> {
        val base = resolveBaseUrl(config)
        require(base.isNotEmpty()) { "provider config is missing a base URL" }
        val url = "$base/models"
        val text = http.getJson(url, bearerToken = config.apiKey)
        return parseModelsResponse(text)
    }

    /** Resolves preset defaults (OpenRouter/NIM base URLs) for a config. */
    fun resolveBaseUrl(config: AiProviderConfig): String =
        when (config.type) {
            AiProviderType.OpenRouter -> openRouterBaseUrl
            AiProviderType.NvidiaNim -> nimBaseUrl
            AiProviderType.Custom -> config.baseUrl.trimEnd('/')
        }

    /** Builds the outbound chat/completions JSON body (pure; testable offline). */
    internal fun buildChatBody(
        config: AiProviderConfig,
        messages: List<AiMessage>,
    ): JsonObject =
        buildJsonObject {
            put("model", config.model)
            put(
                "messages",
                buildJsonArray {
                    messages.forEach { message ->
                        add(
                            buildJsonObject {
                                put("role", wireRole(message.role))
                                put("content", message.content)
                            },
                        )
                    }
                },
            )
            put("temperature", config.temperature)
            put("max_tokens", config.maxTokens)
        }

    /** Parses a chat/completions response (pure; testable offline). */
    internal fun parseChatResponse(text: String): AiChatResult {
        val v =
            try {
                Json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                error("invalid chat response: ${e.message}")
            }
        val choices = v["choices"] as? kotlinx.serialization.json.JsonArray
        val choice =
            choices?.firstOrNull() as? JsonObject
                ?: error("chat response contained no choices")
        val message = choice["message"] as? JsonObject
        val usage = v["usage"] as? JsonObject
        return AiChatResult(
            content = message?.str("content").orEmpty(),
            model = v.str("model").orEmpty(),
            promptTokens = usage?.longOrNull("prompt_tokens") ?: 0,
            completionTokens = usage?.longOrNull("completion_tokens") ?: 0,
        )
    }

    /** Parses a GET {base}/models response into the list of model ids. */
    internal fun parseModelsResponse(text: String): List<String> {
        val v =
            try {
                Json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                error("invalid models response: ${e.message}")
            }
        val data = v["data"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return data
            .mapNotNull { (it as? JsonObject)?.str("id") }
            .filter { it.isNotEmpty() }
    }

    private fun wireRole(role: com.secretarrow.flgo.core.data.model.AiRole): String =
        when (role) {
            com.secretarrow.flgo.core.data.model.AiRole.User -> "user"
            com.secretarrow.flgo.core.data.model.AiRole.Assistant -> "assistant"
            com.secretarrow.flgo.core.data.model.AiRole.System -> "system"
        }
}
