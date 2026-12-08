package com.secretarrow.flgo.core.ai

import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.chain.longOrNull
import com.secretarrow.flgo.core.chain.obj
import com.secretarrow.flgo.core.data.model.AiChatResult
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiProviderType
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.net.FlHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

/**
 * The model produced no usable answer: blank `content` with no tool calls and
 * no `reasoning_content` fallback. Typed so callers can distinguish it from
 * transport or provider failures and never persist an empty message.
 */
class AiEmptyAnswerException(
    message: String,
) : IllegalStateException(message)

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
    /**
     * `reasoning_content`/`reasoning` text of reasoning models (deepseek-r1,
     * qwq) whose `content` stays null — used as the fallback answer.
     */
    val reasoning: String = "",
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
 * [chat] is the plain (tool-free) path; [chatWithTools] parses `tool_calls`
 * out of the assistant message. Both fail with [AiEmptyAnswerException] when
 * the final answer is blank (no content, no content parts, no reasoning text)
 * so callers never store an empty message.
 */
class AiClient(
    private val http: FlHttp,
    private val openRouterBaseUrl: String = FlConstants.AI_OPENROUTER_BASE,
    private val nimBaseUrl: String = FlConstants.AI_NIM_BASE,
) {
    /**
     * Dedicated long-timeout HTTP plumbing for chat generations: reasoning
     * models and large prompts routinely exceed the shared 60 s call budget,
     * so chat POSTs run on [FlHttp.withAiTimeouts] (300 s). `models()` and the
     * plain [http] stay on the shared short-timeout client.
     */
    private val chatHttp: FlHttp = http.withAiTimeouts()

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
        val content = messageContent(message)
        ensureUsableAnswer(content)
        return AiChatResult(
            content = content,
            model = primitiveText(v["model"]).orEmpty(),
            promptTokens = usage?.longOrNull("prompt_tokens") ?: 0,
            completionTokens = usage?.longOrNull("completion_tokens") ?: 0,
        )
    }

    /**
     * Parses a tool-calling chat/completions response (pure; testable offline).
     *
     * Tool calls with a missing, empty or null `id` are synthesized as
     * `call_<index>` instead of being dropped — dropping one silently left the
     * model's request unanswered and produced empty replies. A response with
     * neither tool calls nor answer text (content, content parts or reasoning)
     * throws [AiEmptyAnswerException].
     */
    internal fun parseToolChatResponse(text: String): AiToolChatResult {
        val v = parseRoot(text)
        val choice = firstChoice(v)
        val message = choice["message"] as? JsonObject
        val toolCalls = parseToolCalls(message)
        val usage = v["usage"] as? JsonObject
        val content = contentText(message?.get("content"))
        val reasoning = reasoningText(message)
        if (toolCalls.isEmpty()) ensureUsableAnswer(content.ifBlank { reasoning })
        return AiToolChatResult(
            content = content,
            toolCalls = toolCalls,
            model = primitiveText(v["model"]).orEmpty(),
            promptTokens = usage?.longOrNull("prompt_tokens") ?: 0,
            completionTokens = usage?.longOrNull("completion_tokens") ?: 0,
            reasoning = reasoning,
        )
    }

    /** Parses a GET {base}/models response into the list of model ids. */
    internal fun parseModelsResponse(text: String): List<String> {
        val v = parseRoot(text)
        val data = v["data"] as? JsonArray ?: return emptyList()
        return data
            .mapNotNull { element ->
                val entry = element as? JsonObject ?: return@mapNotNull null
                primitiveText(entry["id"])
            }.filter { it.isNotEmpty() }
    }

    /**
     * Posts a chat body with provider headers on the dedicated AI client.
     *
     * Chat generations are paid and non-idempotent: the transport retry that
     * other POSTs get would re-send the generation (double token spend) after
     * the first attempt already timed out, so it is disabled here.
     */
    private fun postChat(
        config: AiProviderConfig,
        url: String,
        body: JsonObject,
    ): String {
        val response =
            chatHttp.postJson(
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
                retryOnTransportError = false,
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

    /**
     * `message.content` as answer text: a JSON null reads as empty, a JSON
     * array of parts concatenates the text of its `{"type":"text"}` entries,
     * and a blank content falls back to the reasoning text of reasoning models
     * (deepseek-r1, qwq) that keep `content` null.
     */
    private fun messageContent(message: JsonObject?): String {
        if (message == null) return ""
        return contentText(message["content"]).ifBlank { reasoningText(message) }
    }

    /**
     * Content as plain text: a JSON null (tool-call turns) or a missing field
     * reads as empty; a JSON array concatenates the text fields of its text
     * parts ({"type":"text","text":…}); a primitive is used verbatim.
     */
    private fun contentText(content: JsonElement?): String =
        when (content) {
            null, is JsonNull -> ""
            is JsonArray ->
                content.mapNotNull { part -> textPart(part) }.joinToString("")
            is JsonPrimitive -> content.content
            else -> ""
        }

    /** Text of one content part: `{"type":"text","text":…}` (type optional). */
    private fun textPart(part: JsonElement): String? {
        val obj = part as? JsonObject ?: return null
        val type = primitiveText(obj["type"])
        if (type != null && type != "text") return null
        return primitiveText(obj["text"])
    }

    /** `reasoning_content` (OpenRouter, NIM) or `reasoning` text of the message. */
    private fun reasoningText(message: JsonObject?): String {
        if (message == null) return ""
        return contentText(message["reasoning_content"]).ifBlank { contentText(message["reasoning"]) }
    }

    /**
     * Fails a final answer that is still blank: reasoning models without the
     * fallback and providers that return an empty completion otherwise
     * persisted an invisible empty assistant bubble.
     */
    private fun ensureUsableAnswer(content: String) {
        if (content.isBlank()) {
            throw AiEmptyAnswerException("The model returned an empty answer — try another model.")
        }
    }

    /**
     * Parses the assistant `tool_calls` array. A missing, empty or JSON-null
     * id is synthesized as `call_<index>` instead of dropping the call; calls
     * without a function name are still dropped (they cannot be executed).
     */
    private fun parseToolCalls(message: JsonObject?): List<AiToolCall> =
        (message?.get("tool_calls") as? JsonArray)
            ?.mapIndexedNotNull { index, element ->
                val call = element as? JsonObject ?: return@mapIndexedNotNull null
                val function = call.obj("function") ?: return@mapIndexedNotNull null
                val name = primitiveText(function["name"]).orEmpty()
                if (name.isEmpty()) return@mapIndexedNotNull null
                val rawId = primitiveText(call["id"]).orEmpty()
                AiToolCall(
                    id = rawId.ifBlank { "call_$index" },
                    name = name,
                    arguments = primitiveText(function["arguments"])?.takeIf { it.isNotBlank() } ?: "{}",
                )
            }.orEmpty()

    /**
     * Text of a JSON primitive, or null for missing values, JSON nulls and
     * the literal "null" — independent of the shared str() helper's null
     * handling, so a missing id/name never masquerades as the string "null".
     */
    private fun primitiveText(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.content.takeIf { it != "null" }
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
