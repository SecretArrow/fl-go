package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.crypto.Ss58
import com.secretarrow.flgo.core.net.FlHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Faucet https://faucet.flop.network integration (port of core/src/faucet.rs).
 *
 * - `GET /limits` → live status summary (whole-FLOP strings).
 * - `POST /v1/testnet/agent-claims` `{"address":"5…"}` — captcha-gated: on
 *   any HTTP error or error JSON the claim result flips to
 *   `requiresWeb = true` with the web faucet URL instead of failing.
 */
class FaucetClient(
    private val http: FlHttp,
    private val faucetUrl: String = FlConstants.FAUCET_URL,
) {
    /** Faucet status summary summarized from GET /limits. */
    data class FaucetStatus(
        val status: String,
        val balanceFlop: String,
        val dailyCapUsedFlop: String,
        val dailyCapLimitFlop: String,
        val dailyCapRemainingFlop: String,
        val grantFlop: String,
        val refillFlop: String,
        val rolling24hCapFlop: String,
        val minimumRefillSpendFlop: String,
        val chatStarterAvailable: Boolean,
        val chatStarterUrl: String?,
        val cooldownSeconds: Long,
        val claimPath: String?,
        val faucetUrl: String,
    )

    /** Result of trying to claim from the faucet. */
    data class FaucetClaim(
        val granted: Boolean,
        val amountFlop: String?,
        val requiresWeb: Boolean,
        val url: String,
        val message: String,
    )

    /** GET /limits, summarized (whole-FLOP strings). */
    fun status(): FaucetStatus = parseLimits(http.getText("$faucetUrl/limits"))

    /**
     * POST /v1/testnet/agent-claims. When the server requires a captcha (HTTP
     * error or error JSON — or a plain network failure), returns
     * `requiresWeb = true` with the web faucet URL instead of an error.
     */
    fun claim(address: String): FaucetClaim {
        // Validate the SS58 address first so bad input surfaces as a core error
        // rather than an "open the web faucet" fallback.
        Ss58.decode(address)
        val url = "$faucetUrl/v1/testnet/agent-claims"
        val body = buildJsonObject { put("address", address) }
        return try {
            val response = http.postJson(url, Json.encodeToString(JsonObject.serializer(), body))
            if (response.isSuccessful) {
                parseClaimSuccess(response.body)
            } else {
                webFallback("HTTP ${response.code}: ${response.body.take(300)}")
            }
        } catch (e: java.io.IOException) {
            webFallback(e.message ?: "network error")
        }
    }

    /** Seconds left on the faucet claim cooldown; 0 means a claim is allowed now (saturating). */
    fun cooldownRemaining(
        cooldownSeconds: Long,
        lastClaimEpoch: Long,
        nowEpoch: Long,
    ): Long = ((lastClaimEpoch + cooldownSeconds) - nowEpoch).coerceAtLeast(0)

    /** Parses GET /limits into the summary. */
    internal fun parseLimits(text: String): FaucetStatus {
        val v =
            try {
                Json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                error("invalid /limits JSON: ${e.message}")
            }
        val faucet = v.obj("faucet") ?: JsonObject(emptyMap())
        val agent = faucet.obj("agent") ?: v.obj("agent") ?: JsonObject(emptyMap())
        val daily = faucet.obj("dailyCap") ?: v.obj("dailyCap") ?: JsonObject(emptyMap())
        val chat = agent.obj("chatStarter") ?: JsonObject(emptyMap())
        return FaucetStatus(
            status = faucet.str("status") ?: "unknown",
            balanceFlop = faucet.numStr("balanceFlop"),
            dailyCapUsedFlop = daily.numStr("usedFlop"),
            dailyCapLimitFlop = daily.numStr("limitFlop"),
            dailyCapRemainingFlop = daily.numStr("remainingFlop"),
            grantFlop = agent.numStr("grantFlop"),
            refillFlop = agent.numStr("refillFlop"),
            rolling24hCapFlop = agent.numStr("rolling24HourCapFlop"),
            minimumRefillSpendFlop = agent.numStr("minimumRefillSpendFlop"),
            chatStarterAvailable = chat.boolOrNull("available") ?: false,
            chatStarterUrl = chat.str("url"),
            cooldownSeconds = agent.longOrNull("cooldownSeconds") ?: 0,
            claimPath = agent.str("claimPath"),
            faucetUrl = faucetUrl,
        )
    }

    /**
     * Parses a successful (HTTP 2xx) claim response. The endpoint is captcha
     * gated, so an `{"error": …}` payload still means "use the web faucet".
     */
    internal fun parseClaimSuccess(text: String): FaucetClaim {
        val v =
            try {
                Json.parseToJsonElement(text)
            } catch (_: Exception) {
                return claimGranted(null, "")
            }
        val obj = v as? JsonObject
        if (obj == null) return claimGranted(null, "")
        val error = obj["error"]
        if (error != null && error !is kotlinx.serialization.json.JsonNull) {
            return webFallback(error.toString())
        }
        val amount = listOf("amountFlop", "amount", "grantedFlop", "flop").firstNotNullOfOrNull { obj.numStrOrNull(it) }
        val message = obj.str("message").orEmpty()
        return claimGranted(amount, message)
    }

    private fun claimGranted(
        amount: String?,
        message: String,
    ): FaucetClaim =
        FaucetClaim(
            granted = true,
            amountFlop = amount,
            requiresWeb = false,
            url = faucetUrl,
            message = message.take(300),
        )

    private fun webFallback(message: String): FaucetClaim =
        FaucetClaim(
            granted = false,
            amountFlop = null,
            requiresWeb = true,
            url = faucetUrl,
            message = message.take(300),
        )
}
