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
 * Outcome classification follows the SDK exactly:
 * - 2xx + `{success:true, amount>0, txHash}` → Granted (still reconcile on-chain later);
 * - definitive server refusals (`faucet_busy`, `signing_held`, `transfer_failed`,
 *   `transfer_preparation_failed`) and all other 4xx (incl. 429) → Refused;
 * - other 5xx / 408 / transport failures → Unknown — reconcile the SAME
 *   address+nonce+signature, never a fresh nonce;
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
     */
    fun claim(
        address: String,
        nonce: String,
        signatureHex: String,
        chatStarterToken: String? = null,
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
        return try {
            val response = http.postJson("$faucetUrl$AGENT_CLAIM_PATH", Json.encodeToString(JsonObject.serializer(), body))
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

    /** GET /limits — full pools/caps/cooldown snapshot. */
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
        val ipPerDay = perClient.longOrNull("ipGrantsPerDay")?.toInt() ?: 0
        return FaucetStatusSnapshot(
            status = faucet.str("status") ?: "unknown",
            funded = faucet.boolOrNull("funded") ?: false,
            balanceFlop = faucet.longOrZero("balanceFlop"),
            minBalanceFlop = faucet.longOrZero("minBalanceFlop"),
            dailyCapLimitFlop = daily.longOrZero("limitFlop"),
            dailyCapUsedFlop = daily.longOrZero("usedFlop"),
            dailyCapRemainingFlop = daily.longOrZero("remainingFlop"),
            grantFlop = agent.longOrZero("grantFlop"),
            refillFlop = agent.longOrZero("refillFlop"),
            rolling24hCapFlop = agent.longOrZero("rolling24HourCapFlop"),
            minimumRefillSpendFlop = agent.doubleOrNull("minimumRefillSpendFlop") ?: 0.5,
            cooldownSeconds = agent.longOrNull("cooldownSeconds") ?: 0,
            pendingGrants = faucet.longOrNull("pendingGrants")?.toInt() ?: 0,
            chatStarterAvailable = chat.boolOrNull("available") ?: false,
            chatStarterSitekey = chat.str("sitekey"),
            ordinaryStarterPool = pools.parsePool("ordinaryStarter"),
            refillPool = pools.parsePool("refill"),
            chatStarterPool = pools.parsePool("chatStarter"),
            perClient =
                FaucetPerClientSnapshot(
                    ipGrantsPerDay = ipPerDay,
                    ipRangeGrantsPerDay = perClient.longOrNull("ipRangeGrantsPerDay")?.toInt() ?: 0,
                    ipCooldownSeconds = perClient.longOrNull("ipCooldownSeconds") ?: 0,
                ).takeIf { it.ipGrantsPerDay > 0 },
            asOfEpochMs = System.currentTimeMillis(),
            dailyCapNextFreeAtEpochMs = isoToEpochMs(daily.str("nextFreeAt")),
            rolloverRequiresSpend = agent.boolOrNull("rolloverRequiresSpend"),
            claimPath = agent.str("claimPath"),
            faucetSigner = faucet.str("signer"),
            indexerReady = claimService.boolOrNull("indexerReady"),
        )
    }

    // ------------------------------------------------------------------
    // Classification (SDK-exact)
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
        val kind =
            when {
                reason?.contains("captcha", ignoreCase = true) == true || message.contains("captcha", ignoreCase = true) -> ClaimOutcomeKind.RequiresWeb
                reason != null && reason in definitiveRefusals -> ClaimOutcomeKind.Refused
                status >= 500 || status == 408 -> ClaimOutcomeKind.Unknown
                else -> ClaimOutcomeKind.Refused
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

    private fun parseRetryAfterSeconds(header: String?): Long? =
        header
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { value ->
                value.toLongOrNull()?.coerceAtLeast(0)
                    ?: runCatching { ChronoUnit.SECONDS.between(Instant.now(), Instant.parse(value)) }.getOrNull()?.coerceAtLeast(0)
            }

    private fun isoToEpochMs(iso: String?): Long? = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    private fun JsonObject?.parsePool(key: String): FaucetPoolSnapshot? {
        val p = this?.obj(key) ?: return null
        return FaucetPoolSnapshot(
            limitFlop = p.longOrZero("limitFlop"),
            usedFlop = p.longOrZero("usedFlop"),
            remainingFlop = p.longOrZero("remainingFlop"),
            nextFreeAtEpochMs = isoToEpochMs(p.str("nextFreeAt")),
        )
    }

    private fun JsonObject?.longOrZero(key: String): Long = longOrNull(key) ?: 0L

    companion object {
        /** Official claim message prefix (SDK: d10AgentClaimMessage). */
        const val CLAIM_MESSAGE_PREFIX = "flop-faucet-agent/v1"

        /** The D10 Testnet faucet's agent claim route. */
        const val AGENT_CLAIM_PATH = "/v1/testnet/agent-claims"
    }
}
