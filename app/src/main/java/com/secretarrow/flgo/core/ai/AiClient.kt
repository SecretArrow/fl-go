package com.secretarrow.flgo.core.ai

import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.chain.longOrNull
import com.secretarrow.flgo.core.chain.obj
import com.secretarrow.flgo.core.chain.str
import com.secretarrow.flgo.core.data.model.AiChatResult
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiProviderType
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.net.FlHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/*
 * OpenAI-compatible chat client types: the parsed tool-call shapes of a
 * chat response ([AiToolCall], [AiToolChatResult]) and the loop messages that
 * carry tool exchanges ([ToolLoopM[message]).
 */

/** Assistant-issued tool call in the OpenAI wire format (arguments stay a raw JSON string). */
data class AiToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

/** Result of a tools-enabled chat call: content plus the parsed tool calls. */
data class AiToolChatResult(
    val content: String,
    val toolCalls: List<AiToolCall> = emptyList(),
    val model: String = "",
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
) {
    /** True when the assistant wants tools executed instead of a plain answer. */
    val hasToolCalls: Boolean
        get() = toolCalls.isNotEmpty()
}

/** Messages of a tool-calling loop — a superset of the plain [AiM[message] turns. */
sealed interface ToolLoopMessage {
    /** Plain system/user/assistant turn. */
    data class Plain(
        val role: AiRole,
        val content: String,
    ) : ToolLoopMessage

    /** Assistant turn that requested tool calls, echoed back to the provider. */
    data class AssistantToolCalls(
        val content: String,
        val toolCalls: List<AiToolCall>,
    ) : ToolLoopMessage

    /** Tool result turn: {"role":"tool","tool_call_id":…,"content":…}. */
    data class ToolResult(
        val toolCallId: String,
        val content: String,
    ) : ToolLoopMessage
}

/**
 * OpenAI-compatible chat client (OpenRouter, NVIDIA NIM, custom providers) —
 * port of core/src/ai.rs.
 *
 * - `POST {base}/chat/completions` with
 *   `{"model":…,"messages":[{"role":…,"content":…}],"temperature":…,"max_tokens":…}`
 *   and, when tools are provided, the OpenAI `tools` array plus
 *   `tool_choice:"auto"` ([chatWithTools])
 * - `GET {base}/models` → `{"data":[{"id":…}]}` (model picker + connection test)
 * - auth: `Authorization: Bearer <key>`; OpenRouter additionally gets
 *   `HTTP-Referer` and `X-Title` headers.
 *
 * The wire format needs lowercase roles ("user"/"assistant"/"system"); the
 * app model enum serializes as capitalized names, so the mapping happens here.
 * [chat] is the plain (tool-free) path and stays fully backward compatible;
 * [chatWithTools] parses `tool_calls` out of the assistant message.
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
        val url = "${requireBase(config)}/chat/completions"
        return parseChatResponse(postChat(config, url, buildChatBody(config, messages)))
    }

    /**
     * POST {base}/chat/completions with the OpenAI `tools` array and
     * `tool_choice:"auto"` appended (only when [tools] is not empty).
     * Parses `tool_calls` (id, function name, JSON-string arguments) from the
     * assistant message alongside its content.
     */
    fun chatWithTools(
        config: AiProviderConfig,
        messages: List<ToolLoopMessage>,
        tools: List<ToolSpec>,
    ): AiToolChatResult {
        require(messages.isNotEmpty()) { "messages must not be empty" }
        val url = "${requireBase(config)}/chat/completions"
        return parseToolChatResponse(postChat(config, url, buildToolChatBody(config, messages, tools)))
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

    /** Builds the outbound tool-calling body (pure; testable offline). */
    internal fun buildToolChatBody(
        config: AiProviderConfig,
        messages: List<ToolLoopMessage>,
        tools: List<ToolSpec>,
    ): JsonObject =
        buildJsonObject {
            put("model", config.model)
            put(
                "messages",
                buildJsonArray {
                    messages.forEach { message -> add(toolLoopWireJson(message)) }
                },
            )
            put("temperature", config.temperature)
            put("max_tokens", config.maxTokens)
            if (tools.isNotEmpty()) {
                put("tools", buildToolsArray(tools))
                put("tool_choice", "auto")
            }
        }

    /** Parses a chat/completions response (pure; testable offline). */
    internal fun parseChatResponse(text: String): AiChatResult {
        val v = parseRoot(text)
        val choice = firstChoice(v)
        val message = choice["message"] as? JsonObject
        val usage = v["usage"] as? JsonObject
        return AiChatResult(
            content = message?.str("content").orEmpty(),
            model = v.str("model").orEmpty(),
            promptTokens = usage?.longOrNull("prompt_tokens") ?: 0,
            completionTokens = usage?.longOrNull("completion_tokens") ?: 0,
        )
    }

    /** Parses a tool-calling chat/completions response (pure; testable offline). */
    internal fun parseToolChatResponse(text: String): AiToolChatResult {
        val v = parseRoot(text)
        val choice = firstChoice(v)
        val message = choice["message"] as? JsonObject
        val toolCalls =
            (message?.get("tool_calls") as? JsonArray)
                ?.mapNotNull { element ->
                    val call = element as? JsonObject ?: return@mapNotNull null
                    val function = call.obj("function") ?: return@mapNotNull null
                    val id = call.str("id").orEmpty()
                    val name = function.str("name").orEmpty()
                    if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                    AiToolCall(
                        id = id,
                        name = name,
                        arguments = function.str("arguments")?.ifBlank { null } ?: "{}",
                    )
                }.orEmpty()
        val usage = v["usage"] as? JsonObject
        return AiToolChatResult(
            content = messageContent(message),
            toolCalls = toolCalls,
            model = v.str("model").orEmpty(),
            promptTokens = usage?.longOrNull("prompt_tokens") ?: 0,
            completionTokens = usage?.longOrNull("completion_tokens") ?: 0,
        )
    }

    /** Parses a GET {base}/models response into the list of model ids. */
    internal fun parseModelsResponse(text: String): List<String> {
        val v = parseRoot(text)
        val data = v["data"] as? JsonArray ?: return emptyList()
        return data
            .mapNotNull { (it as? JsonObject)?.str("id") }
            .filter { it.isNotEmpty() }
    }

    /** Posts a chat body with provider headers, mapping HTTP failures as today. */
    private fun postChat(
        config: AiProviderConfig,
        url: String,
        body: JsonObject,
    ): String {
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
        return response.body
    }

    private fun requireBase(config: AiProviderConfig): String {
        require(config.model.isNotEmpty()) { "provider config is missing a model" }
        val base = resolveBaseUrl(config)
        require(base.isNotEmpty()) { "provider config is missing a base URL" }
        return base
    }

    private fun parseRoot(text: String): JsonObject =
        try {
            Json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            error("invalid chat response: ${e.message}")
        }

    private fun firstChoice(v: JsonObject): JsonObject {
        val choices = v["choices"] as? JsonArray
        return choices?.firstOrNull() as? JsonObject
            ?: error("chat response contained no choices")
    }

    /** `message.content` as text; a JSON null (tool-call turns) reads as empty. */
    private fun messageContent(message: JsonObject?): String {
        val content = (message?.get("content") as? JsonPrimitive) ?: return ""
        if (content is JsonNull) return ""
        return content.content
    }

    /** Serializes one loop message to its OpenAI wire object. */
    private fun toolLoopWireJson(message: ToolLoopMessage): JsonObject =
        when (message) {
            is ToolLoopMessage.Plain ->
                buildJsonObject {
                    put("role", wireRole(message.role))
                    put("content", message.content)
                }
            is ToolLoopMessage.AssistantToolCalls ->
                buildJsonObject {
                    put("role", "assistant")
                    put(
                        "content",
                        if (message.content.isBlank()) JsonNull else JsonPrimitive(message.content),
                    )
                    put(
                        "tool_calls",
                        buildJsonArray {
                            message.toolCalls.forEach { call ->
                                add(
                                    buildJsonObject {
                                        put("id", call.id)
                                        put("type", "function")
                                        putJsonObject("function") {
                                            put("name", call.name)
                                            put("arguments", call.arguments)
                                        }
                                    },
                                )
                            }
                        },
                    )
                }
            is ToolLoopMessage.ToolResult ->
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", message.toolCallId)
                    put("content", message.content)
                }
        }

    private fun wireRole(role: AiRole): String =
        when (role) {
            AiRole.User -> "user"
            AiRole.Assistant -> "assistant"
            AiRole.System -> "system"
        }
}
