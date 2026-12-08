package com.secretarrow.flgo.core.ai

import com.secretarrow.flgo.core.data.model.AirdropTask
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.ClaimEligibility
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.GuideContent
import com.secretarrow.flgo.core.data.model.NetworkStats
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.core.data.model.WalletAccount
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/*
 * OpenAI-compatible function calling for the FL Assistant: the tool catalog
 * (assistantToolSpecs), the read-only data sources the tools call
 * (AssistantToolContext) and the dispatcher that turns tool calls into JSON
 * results (ToolExecutor).
 *
 * Every tool is strictly read-only: the assistant can look up live app data
 * and build a faucet claim PLAN, but it never signs, never claims and never
 * sees seed phrases, private keys or DID secrets.
 */

/** Tool names of the FL Assistant catalog (see [assistantToolSpecs]). */
private const val TOOL_FAUCET_STATUS = "get_faucet_status"

private const val TOOL_WALLET_OVERVIEW = "get_wallet_overview"

private const val TOOL_TASK_PROGRESS = "get_task_progress"

private const val TOOL_CAMPAIGNS = "get_campaigns"

private const val TOOL_GUIDE_SECTIONS = "get_guide_sections"

private const val TOOL_NETWORK_STATS = "get_network_stats"

private const val TOOL_CLAIM_HISTORY = "get_claim_history"

private const val TOOL_ANNOUNCEMENTS = "get_announcements"

private const val TOOL_PREPARE_CLAIM = "prepare_faucet_claim"

/** Deterministic instruction every faucet claim plan carries. */
const val CLAIM_PLAN_INSTRUCTION: String =
    "This is a plan only — the assistant never executes claims. The user must review and confirm it in the Wallet tab."

/** `{"type":"object","properties":{}}` — the schema of tools without arguments. */
private val NO_PARAMETERS: JsonObject =
    JsonObject(
        mapOf(
            "type" to JsonPrimitive("object"),
            "properties" to JsonObject(emptyMap()),
        ),
    )

/** One function tool offered to the model (one entry of the OpenAI `tools` array). */
data class ToolSpec(
    val name: String,
    val description: String,
    val parametersJson: JsonObject,
) {
    /** OpenAI wire form: {"type":"function","function":{name,description,parameters}}. */
    fun toWireJson(): JsonObject =
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", this@ToolSpec.name)
                put("description", this@ToolSpec.description)
                put("parameters", this@ToolSpec.parametersJson)
            }
        }
}

/** All read-only tools the FL Assistant can call, in catalog order. */
fun assistantToolSpecs(): List<ToolSpec> =
    listOf(
        ToolSpec(
            name = TOOL_FAUCET_STATUS,
            description = "Live FLOP faucet status: pools, daily caps, cooldown, per-IP limits and health. Read-only.",
            parametersJson = NO_PARAMETERS,
        ),
        ToolSpec(
            name = TOOL_WALLET_OVERVIEW,
            description =
                "All local wallets with addresses, FLOP balances and faucet claim states. " +
                    "Seed phrases and DID secrets are never available.",
            parametersJson = NO_PARAMETERS,
        ),
        ToolSpec(
            name = TOOL_TASK_PROGRESS,
            description = "The user's airdrop task checklist with done/remaining states.",
            parametersJson = NO_PARAMETERS,
        ),
        ToolSpec(
            name = TOOL_CAMPAIGNS,
            description =
                "Tracked FLOP campaigns with phase (unscored/scored/completed), status and honest reward summaries.",
            parametersJson = NO_PARAMETERS,
        ),
        ToolSpec(
            name = TOOL_GUIDE_SECTIONS,
            description = "The bundled FLOP guide: sections, steps and official links.",
            parametersJson = NO_PARAMETERS,
        ),
        ToolSpec(
            name = TOOL_NETWORK_STATS,
            description = "FLOP network stats: head block, ready miners, escrow, recommended grant and GPU supply.",
            parametersJson = NO_PARAMETERS,
        ),
        ToolSpec(
            name = TOOL_CLAIM_HISTORY,
            description = "Faucet claim history, newest first. Pass accountId to filter to one wallet; omit it for all wallets.",
            parametersJson =
                buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("accountId") {
                            put("type", "string")
                            put("description", "Optional wallet id from get_wallet_overview; omit for all wallets")
                        }
                    }
                },
        ),
        ToolSpec(
            name = TOOL_ANNOUNCEMENTS,
            description = "Recent FLOP ecosystem announcements (docs changes, releases, faucet pool events).",
            parametersJson = NO_PARAMETERS,
        ),
        ToolSpec(
            name = TOOL_PREPARE_CLAIM,
            description =
                "Builds a faucet claim plan for one wallet: eligibility, cooldown countdown and expected grant kind. " +
                    "Read-only — the claim is never executed; the user confirms it in the Wallet tab.",
            parametersJson =
                buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("accountId") {
                            put("type", "string")
                            put("description", "Wallet id from get_wallet_overview")
                        }
                    }
                    putJsonArray("required") {
                        add("accountId")
                    }
                },
        ),
    )

/** Builds the OpenAI `tools` request array from the given specs. */
fun buildToolsArray(specs: List<ToolSpec>): JsonArray =
    buildJsonArray {
        specs.forEach { spec -> add(spec.toWireJson()) }
    }

/** Uniform tool error object — the model can read it and react. */
@Serializable
data class ToolError(
    val error: String,
)

/** One wallet in the read-only overview: address, balance and claim state only. */
@Serializable
data class ToolWallet(
    val accountId: String,
    val name: String,
    val address: String,
    val freeFlop: String? = null,
    val reservedFlop: String? = null,
    val claimState: FaucetClaimState? = null,
)

/** All local wallets plus the id of the active one. */
@Serializable
data class WalletOverview(
    val activeAccountId: String? = null,
    val wallets: List<ToolWallet> = emptyList(),
)

/** One airdrop task with the user's completion state. */
@Serializable
data class ToolTask(
    val taskId: String,
    val title: String,
    val category: String,
    val difficulty: String,
    val description: String,
    val done: Boolean,
)

/** Task checklist summary with done/total counts. */
@Serializable
data class ToolTaskProgress(
    val doneCount: Int,
    val totalCount: Int,
    val tasks: List<ToolTask> = emptyList(),
)

/** Local, honest faucet claim plan — a plan, never an execution. */
@Serializable
data class FaucetClaimPlan(
    val accountId: String,
    val address: String? = null,
    val walletName: String? = null,
    val eligible: Boolean,
    val reason: String,
    val nextEligibleAtEpochMs: Long? = null,
    val expectedKind: String,
    val expectedAmountFlop: Long? = null,
    val instruction: String = CLAIM_PLAN_INSTRUCTION,
)

/**
 * Maps a local eligibility estimate and the cached faucet status into a claim
 * plan: the expected amount follows the expected kind ("starter" reads the
 * first grant, "refill" the refill pool) and is null without a status.
 */
fun buildFaucetClaimPlan(
    account: WalletAccount,
    eligibility: ClaimEligibility,
    status: FaucetStatusSnapshot?,
): FaucetClaimPlan =
    FaucetClaimPlan(
        accountId = account.id,
        address = account.address,
        walletName = account.name,
        eligible = eligibility.eligible,
        reason = eligibility.reason,
        nextEligibleAtEpochMs = eligibility.nextEligibleAtEpochMs,
        expectedKind = eligibility.expectedKind,
        expectedAmountFlop =
            when (eligibility.expectedKind) {
                "refill" -> status?.refillFlop
                else -> status?.grantFlop
            },
        instruction = CLAIM_PLAN_INSTRUCTION,
    )

/**
 * Read-only data sources the assistant tools call, implemented on top of the
 * injected app repositories. Every function is a lookup: no signing, no
 * claiming, no spending — seed phrases, private keys and DID secrets are
 * structurally absent from every return type.
 */
interface AssistantToolContext {
    /** Last cached faucet status snapshot; null when nothing is cached yet. */
    suspend fun faucetStatus(): FaucetStatusSnapshot?

    /** All wallets: addresses, balances and claim states only. */
    suspend fun walletOverview(): WalletOverview

    /** Airdrop task checklist with per-task progress. */
    suspend fun taskProgress(): List<Pair<AirdropTask, TaskState>>

    /** Tracked campaigns (official docs sources only, estimates labeled). */
    suspend fun campaigns(): List<Campaign>

    /** Bundled guide content; null when unavailable. */
    suspend fun guide(): GuideContent?

    /** Cached network stats; null when nothing is synced yet. */
    suspend fun networkStats(): NetworkStats?

    /** Claim history, newest first; a null [accountId] selects all wallets. */
    suspend fun claimHistory(accountId: String?): List<ClaimRecord>

    /** Detected announcements, newest first. */
    suspend fun announcements(): List<Announcement>

    /**
     * Local claim plan for one wallet: eligibility, countdown and expected
     * kind/amount. Strictly a plan — executing a claim is never part of it.
     */
    suspend fun faucetClaimPlan(accountId: String): FaucetClaimPlan
}

/**
 * Dispatches assistant tool calls to an [AssistantToolContext] and returns each
 * result as a JSON string. Unknown tools, invalid arguments and provider
 * failures become `{"error": …}` objects the model can react to; nothing here
 * ever throws (except cancellation).
 */
class ToolExecutor(
    private val context: AssistantToolContext,
) {
    /** Runs one tool call and returns its JSON result (or JSON error object). */
    suspend fun execute(
        name: String,
        argumentsJson: String,
    ): String =
        try {
            dispatch(name, argumentsJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ToolArgumentsException) {
            errorJson(e.message ?: "invalid arguments")
        } catch (e: Exception) {
            errorJson("$name failed: ${e.message ?: e.javaClass.simpleName}")
        }

    private suspend fun dispatch(
        name: String,
        argumentsJson: String,
    ): String =
        when (name) {
            TOOL_FAUCET_STATUS -> {
                val snapshot = context.faucetStatus()
                if (snapshot == null) {
                    errorJson("faucet status unavailable (offline or not refreshed yet)")
                } else {
                    encode(snapshot)
                }
            }
            TOOL_WALLET_OVERVIEW -> encode(context.walletOverview())
            TOOL_TASK_PROGRESS -> {
                val pairs = context.taskProgress()
                encode(
                    ToolTaskProgress(
                        doneCount = pairs.count { (_, state) -> state.done },
                        totalCount = pairs.size,
                        tasks = pairs.map { (task, state) -> task.toToolTask(state.done) },
                    ),
                )
            }
            TOOL_CAMPAIGNS -> encode(context.campaigns())
            TOOL_GUIDE_SECTIONS -> {
                val guide = context.guide()
                if (guide == null) {
                    errorJson("guide unavailable")
                } else {
                    encode(guide)
                }
            }
            TOOL_NETWORK_STATS -> {
                val stats = context.networkStats()
                if (stats == null) {
                    errorJson("network stats unavailable (not synced yet)")
                } else {
                    encode(stats)
                }
            }
            TOOL_CLAIM_HISTORY -> {
                val accountId = optionalString(parseObject(argumentsJson), "accountId")
                encode(context.claimHistory(accountId))
            }
            TOOL_ANNOUNCEMENTS -> encode(context.announcements())
            TOOL_PREPARE_CLAIM -> {
                val accountId = requiredString(parseObject(argumentsJson), "accountId")
                encode(context.faucetClaimPlan(accountId))
            }
            else -> errorJson("unknown tool")
        }

    private fun AirdropTask.toToolTask(done: Boolean): ToolTask =
        ToolTask(
            taskId = id,
            title = title,
            category = category.name,
            difficulty = difficulty.name,
            description = description,
            done = done,
        )

    /** Parses tool arguments defensively: blank means `{}`, anything but a JSON object fails. */
    private fun parseObject(argumentsJson: String): JsonObject {
        val text = argumentsJson.trim()
        if (text.isEmpty()) return JsonObject(emptyMap())
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull()
        return element as? JsonObject ?: throw ToolArgumentsException("arguments must be a JSON object")
    }

    private fun optionalString(
        args: JsonObject,
        key: String,
    ): String? {
        val value = args[key] as? JsonPrimitive ?: return null
        if (!value.isString) throw ToolArgumentsException("$key must be a string")
        return value.content
    }

    private fun requiredString(
        args: JsonObject,
        key: String,
    ): String {
        val value = optionalString(args, key)
        if (value.isNullOrBlank()) throw ToolArgumentsException("$key is required")
        return value
    }

    private fun errorJson(message: String): String = json.encodeToString(ToolError(error = message))

    private inline fun <reified T> encode(value: T): String = json.encodeToString(value)

    private companion object {
        /**
         * Tool JSON is a contract the model reads: default-valued fields —
         * e.g. the claim plan's fixed `instruction` — must never be silently
         * dropped, so defaults are always encoded.
         */
        val json = Json { encodeDefaults = true }
    }
}

/** Argument validation failure — always surfaced to the model as an error JSON object. */
private class ToolArgumentsException(
    message: String,
) : Exception(message)
