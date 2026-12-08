package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.FaucetChainInfo
import com.secretarrow.flgo.core.data.model.FaucetClaimV2Result
import com.secretarrow.flgo.core.data.model.FaucetPerClientSnapshot
import com.secretarrow.flgo.core.data.model.FaucetPoolSnapshot
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.net.FlHttp
import com.secretarrow.flgo.core.net.HttpResponse
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * FLOP Testnet faucet client — the official signed agent-claim protocol
 * (https://faucet.flop.network, contract mirrored from @flop-labs/sdk 0.16.0
 * `claimTestnetAgentFunds`, validated live 2026-12-08).
 *
 * - `GET /chain` → faucet identity; must report testnet + the D10 genesis before
 *   a claim is signed (defends against DNS hijack / stale endpoints).
 * - `GET /limits` → pools, per-client caps, cooldowns and grant sizes.
 * - `POST /v1/testnet/agent-claims` `{address, nonce, signature}` → typed
 *   result. The message is `flop-faucet-agent/v1|<D10 genesis>|<address>|<nonce>`
 *   and the signature is the wallet's sr25519 (SigningContext "substrate").
 *
 * Outcome classification (SDK-definitive refusals stay hard, everything else
 * retries — a WAF/CDN block page or empty 429 must never read as a final no):
 * - 2xx + `{success:true, amount>0, txHash}` → Granted (still reconcile on-chain later);
 * - JSON payload carrying a definitive server refusal (`faucet_busy`,
 *   `signing_held`, `transfer_failed`, `transfer_preparation_failed`) → Refused;
 * - every other 4xx/5xx, unparsable/HTML/empty bodies and transport failures →
 *   Unknown — reconcile the SAME address+nonce+signature, never a fresh nonce;
 * - captcha-gated pools → RequiresWeb (the official web faucet completes them).
 */
class FaucetClientV2(
    private val http: FlHttp,
    private val faucetUrl: String = FlConstants.FAUCET_URL,
) {
    /** Server refusals that are final for the request (SDK: DEFINITIVE_SERVER_REFUSALS). */
    private val definitiveRefusals =
        setOf("faucet_busy", "signing_held", "transfer_failed", "transfer_preparation_failed")

    private val txHashRegex = Regex("^0x[0-9a-fA-F]{64}$")

    // ------------------------------------------------------------------
    // Claim protocol
    // ------------------------------------------------------------------

    /** The exact UTF-8 text the wallet key signs for one claim (SDK: d10AgentClaimMessage). */
    fun claimMessage(
        address: String,
        nonce: String,
    ): String = listOf(CLAIM_MESSAGE_PREFIX, FlConstants.D10_GENESIS_HASH, address, nonce).joinToString("|")

    /** True when [info] is the FLOP Testnet faucet bound to the D10 genesis. */
    fun isTestnetFaucet(info: FaucetChainInfo): Boolean = info.network == "testnet" && info.genesisHash.equals(FlConstants.D10_GENESIS_HASH, ignoreCase = true)

    /**
     * POSTs one signed claim. Never throws for HTTP outcomes — every response
     * (or transport failure) is classified into a [FaucetClaimV2Result]. Only a
     * malformed [nonce] is rejected up-front (SDK contract: canonical decimal, 1–19 digits).
     *
     * [claimPath] is the server-advertised claim route from the /limits
     * snapshot; when absent (or not an absolute path) the official
     * [AGENT_CLAIM_PATH] constant is used.
     */
    fun claim(
        address: String,
        nonce: String,
        signatureHex: String,
        chatStarterToken: String? = null,
        claimPath: String? = null,
    ): FaucetClaimV2Result {
        require(nonce.toLongOrNull() != null && nonce.length in 1..19 && !nonce.startsWith("0")) {
            "nonce must be a canonical decimal of 1-19 digits"
        }
        val body =
            buildJsonObject {
                put("address", address)
                put("nonce", nonce)
                put("signature", signatureHex)
                chatStarterToken?.let { put("chatStarterToken", it) }
            }
        val route = (claimPath?.takeIf { it.startsWith("/") } ?: AGENT_CLAIM_PATH)
        val base = faucetUrl.trimEnd('/')
        return try {
            val response = http.postJson("$base/${route.trimStart('/')}", Json.encodeToString(JsonObject.serializer(), body))
            classify(response)
        } catch (e: java.io.IOException) {
            // No HTTP metadata: ambiguous — the request may have been applied.
            FaucetClaimV2Result(
                kind = ClaimOutcomeKind.Unknown,
                message = "network error: ${e.message ?: "request failed"}",
            )
        }
    }

    // ------------------------------------------------------------------
    // Read-only endpoints
    // ------------------------------------------------------------------

    /** GET /chain — identity to verify before signing anything. */
    fun chainInfo(): FaucetChainInfo {
        val v = Json.parseToJsonElement(http.getText("$faucetUrl/chain")).jsonObject
        val bot = v.obj("technocoreBot")
        return FaucetChainInfo(
            network = v.str("network") ?: "",
            chain = v.str("chain") ?: "",
            genesisHash = v.str("genesisHash") ?: "",
            caip2 = v.str("caip2"),
            ss58Format = v.longOrNull("ss58Format")?.toInt() ?: FlConstants.FLOP_SS58_FORMAT,
            decimals = v.longOrNull("decimals")?.toInt() ?: FlConstants.FLOP_DECIMALS,
            tokenSymbol = v.str("tokenSymbol") ?: FlConstants.TOKEN_SYMBOL,
            rpc = v.str("rpc") ?: "",
            faucetBotDid = bot?.str("did"),
            faucetBotRoom = bot?.str("room"),
        )
    }

    /**
     * GET /limits — full pools/caps/cooldown snapshot. FLOP amounts arrive as
     * string-or-number and sometimes FRACTIONAL ("53924578.75") — they floor
     * to whole units so a decimal point never parses to zero and falsely
     * reads as an exhausted budget.
     */
    fun status(): FaucetStatusSnapshot {
        val v = Json.parseToJsonElement(http.getText("$faucetUrl/limits")).jsonObject
        val faucet = v.obj("faucet") ?: JsonObject(emptyMap())
        val agent = faucet.obj("agent") ?: JsonObject(emptyMap())
        val daily = faucet.obj("dailyCap") ?: JsonObject(emptyMap())
        val chat = agent.obj("chatStarter") ?: JsonObject(emptyMap())
        val pools = agent.obj("pools") ?: JsonObject(emptyMap())
        // The live /limits payload nests perClient under faucet; older payloads
        // exposed it at the root — prefer the nested block, keep the fallback.
        val perClient = faucet.obj("perClient") ?: v.obj("perClient") ?: JsonObject(emptyMap())
        val claimService = v.obj("claimService") ?: JsonObject(emptyMap())
        return FaucetStatusSnapshot(
            status = faucet.str("status") ?: "unknown",
            funded = faucet.boolOrNull("funded") ?: false,
            balanceFlop = faucet.flooredLongOrNull("balanceFlop") ?: 0L,
            minBalanceFlop = faucet.flooredLongOrNull("minBalanceFlop") ?: 0L,
            dailyCapLimitFlop = daily.flooredLongOrNull("limitFlop") ?: 0L,
            dailyCapUsedFlop = daily.flooredLongOrNull("usedFlop") ?: 0L,
            dailyCapRemainingFlop = daily.flooredLongOrNull("remainingFlop") ?: 0L,
            grantFlop = agent.flooredLongOrNull("grantFlop") ?: 0L,
            refillFlop = agent.flooredLongOrNull("refillFlop") ?: 0L,
            rolling24hCapFlop = agent.flooredLongOrNull("rolling24HourCapFlop") ?: 0L,
            minimumRefillSpendFlop = agent.doubleOrNull("minimumRefillSpendFlop") ?: 0.5,
            cooldownSeconds = agent.longOrNull("cooldownSeconds") ?: 0,
            pendingGrants = faucet.longOrNull("pendingGrants")?.toInt() ?: 0,
            chatStarterAvailable = chat.boolOrNull("available") ?: false,
            chatStarterSitekey = chat.str("sitekey"),
            ordinaryStarterPool = pools.parsePool("ordinaryStarter"),
            refillPool = pools.parsePool("refill"),
            chatStarterPool = pools.parsePool("chatStarter"),
            perClient = parsePerClient(perClient),
            asOfEpochMs = System.currentTimeMillis(),
            dailyCapNextFreeAtEpochMs = isoToEpochMs(daily.str("nextFreeAt")),
            rolloverRequiresSpend = agent.boolOrNull("rolloverRequiresSpend"),
            claimPath = agent.str("claimPath"),
            faucetSigner = faucet.str("signer"),
            indexerReady = claimService.boolOrNull("indexerReady"),
        )
    }

    /** Builds the per-client (per-IP) block, or null when the server hides it. */
    private fun parsePerClient(perClient: JsonObject): FaucetPerClientSnapshot? =
        FaucetPerClientSnapshot(
            ipGrantsPerDay = perClient.longOrNull("ipGrantsPerDay")?.toInt() ?: 0,
            ipRangeGrantsPerDay = perClient.longOrNull("ipRangeGrantsPerDay")?.toInt() ?: 0,
            ipCooldownSeconds = perClient.longOrNull("ipCooldownSeconds") ?: 0,
        ).takeIf { it.ipGrantsPerDay > 0 }

    // ------------------------------------------------------------------
    // Classification (SDK-definitive refusals, retry-first otherwise)
    // ------------------------------------------------------------------

    internal fun classify(response: HttpResponse): FaucetClaimV2Result {
        val status = response.code
        val text = response.body
        if (response.isSuccessful) {
            val obj = parseObject(text) ?: return unknown(status, "unparseable success response")
            val error = obj.str("error")
            if (error != null) {
                return refused(status, reason = obj.str("reason"), action = obj.str("action"), message = error)
            }
            val amount = obj.longOrNull("amount")
            val txHash = obj.str("txHash")
            val transferStatus = obj.str("status")?.takeIf { it == "included" || it == "finalized" }
            return if (isGrantedPayload(obj.boolOrNull("success"), amount, txHash)) {
                FaucetClaimV2Result(
                    kind = ClaimOutcomeKind.Granted,
                    amountFlop = amount,
                    txHash = txHash,
                    transferStatus = transferStatus,
                    tier = obj.str("tier"),
                    message = obj.str("message"),
                    rewardGuidance = obj.str("rewardGuidance"),
                    inferenceSpendUrl = obj.str("inferenceSpendUrl"),
                    httpStatus = status,
                )
            } else {
                unknown(status, "incomplete success payload")
            }
        }
        val retryAfter = parseRetryAfterSeconds(response.header("Retry-After"))
        val obj = parseObject(text)
        val reason = obj?.str("reason")
        val action = obj?.str("action")
        val message = obj?.str("error")?.takeIf { it.isNotBlank() } ?: text.take(200)
        val details = obj?.obj("details")
        // Only a JSON payload carrying a definitive server refusal is final.
        // WAF/CDN HTML block pages, empty bodies and any other unrecognized
        // reason stay Unknown (retryable with the SAME nonce) — never a hard
        // Refused, and such outcomes never start the wallet cooldown.
        val kind =
            when {
                reason?.contains("captcha", ignoreCase = true) == true || message.contains("captcha", ignoreCase = true) -> ClaimOutcomeKind.RequiresWeb
                reason != null && reason in definitiveRefusals -> ClaimOutcomeKind.Refused
                else -> ClaimOutcomeKind.Unknown
            }
        return FaucetClaimV2Result(
            kind = kind,
            reason = reason,
            action = action,
            message = message.take(300),
            retryAfterSeconds = retryAfter,
            nextEligibleAtEpochMs = if (reason == "agent_daily_cap") isoToEpochMs(details?.str("nextEligibleAt")) else null,
            nextFreeAtEpochMs = if (reason == "daily_cap") isoToEpochMs(details?.str("nextFreeAt")) else null,
            httpStatus = status,
        )
    }

    /** SDK success contract: explicit success flag, positive amount and a well-formed tx hash. */
    private fun isGrantedPayload(
        success: Boolean?,
        amount: Long?,
        txHash: String?,
    ): Boolean = success == true && amount != null && amount > 0 && txHash != null && txHashRegex.matches(txHash)

    private fun parseObject(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

    private fun unknown(
        httpStatus: Int,
        detail: String,
    ): FaucetClaimV2Result = FaucetClaimV2Result(kind = ClaimOutcomeKind.Unknown, message = detail, httpStatus = httpStatus)

    private fun refused(
        httpStatus: Int,
        reason: String?,
        action: String?,
        message: String,
    ): FaucetClaimV2Result = FaucetClaimV2Result(kind = ClaimOutcomeKind.Refused, reason = reason, action = action, message = message.take(300), httpStatus = httpStatus)

    /** `Retry-After` as delay-seconds, ISO instant or RFC-1123 HTTP-date; null when absent/unparsable. */
    private fun parseRetryAfterSeconds(header: String?): Long? =
        header
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { value ->
                value.toLongOrNull()?.coerceAtLeast(0)
                    ?: isoRetryAfterSeconds(value)
                    ?: httpDateRetryAfterSeconds(value)
            }

    /** ISO-8601 instant form (`2026-12-09T04:00:00Z`) → seconds from now. */
    private fun isoRetryAfterSeconds(value: String): Long? = runCatching { ChronoUnit.SECONDS.between(Instant.now(), Instant.parse(value)) }.getOrNull()?.coerceAtLeast(0)

    /** RFC-1123 HTTP-date form (`Tue, 09 Dec 2026 04:00:00 GMT`) resolved against UTC. */
    private fun httpDateRetryAfterSeconds(value: String): Long? =
        runCatching {
            val httpDate = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).withZoneSameInstant(ZoneOffset.UTC)
            ChronoUnit.SECONDS.between(Instant.now(), httpDate.toInstant())
        }.getOrNull()?.coerceAtLeast(0)

    private fun isoToEpochMs(iso: String?): Long? = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    private fun JsonObject?.parsePool(key: String): FaucetPoolSnapshot? {
        val p = this?.obj(key) ?: return null
        return FaucetPoolSnapshot(
            limitFlop = p.flooredLongOrNull("limitFlop") ?: 0L,
            usedFlop = p.flooredLongOrNull("usedFlop") ?: 0L,
            remainingFlop = p.flooredLongOrNull("remainingFlop") ?: 0L,
            nextFreeAtEpochMs = isoToEpochMs(p.str("nextFreeAt")),
        )
    }

    companion object {
        /** Official claim message prefix (SDK: d10AgentClaimMessage). */
        const val CLAIM_MESSAGE_PREFIX = "flop-faucet-agent/v1"

        /** The D10 Testnet faucet's agent claim route. */
        const val AGENT_CLAIM_PATH = "/v1/testnet/agent-claims"
    }
}
