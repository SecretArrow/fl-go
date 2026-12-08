package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.net.FlHttp
import com.secretarrow.flgo.core.net.HttpResponse
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FaucetClientV2.classify] outcome classes: only a JSON payload carrying a
 * definitive server refusal is final — WAF/CDN HTML block pages, empty bodies
 * and unrecognized reasons stay Unknown (retryable, never a wallet cooldown);
 * a JSON null error never fakes a refusal; `Retry-After` accepts delay-seconds,
 * ISO instants and RFC-1123 HTTP-dates; the POST uses the advertised claimPath.
 */
class FaucetClientV2ClassifyTest {
    private val client = FaucetClientV2(FlHttp(), faucetUrl = "https://faucet.example")

    private val txHash = "0x" + "ab".repeat(32)

    @Test
    fun `a well-formed success payload is Granted`() {
        val result =
            client.classify(
                HttpResponse(code = 200, body = """{"success":true,"amount":10,"txHash":"$txHash"}"""),
            )

        assertEquals(ClaimOutcomeKind.Granted, result.kind)
        assertEquals(10L, result.amountFlop)
        assertEquals(txHash, result.txHash)
    }

    @Test
    fun `a JSON null error in a 2xx payload is not classified Refused`() {
        val result =
            client.classify(
                HttpResponse(code = 200, body = """{"success":true,"amount":10,"txHash":"$txHash","error":null}"""),
            )

        assertEquals("a JSON null is an absent field, not an error", ClaimOutcomeKind.Granted, result.kind)
    }

    @Test
    fun `an incomplete 2xx payload with a JSON null error stays Unknown`() {
        val result = client.classify(HttpResponse(code = 200, body = """{"ok":true,"error":null}"""))

        assertEquals(ClaimOutcomeKind.Unknown, result.kind)
    }

    @Test
    fun `a definitive server refusal is Refused`() {
        val result =
            client.classify(
                HttpResponse(code = 429, body = """{"error":"faucet is busy","reason":"faucet_busy"}"""),
            )

        assertEquals(ClaimOutcomeKind.Refused, result.kind)
        assertEquals("faucet_busy", result.reason)
    }

    @Test
    fun `a non-JSON WAF block page stays Unknown - never a hard Refused`() {
        val result =
            client.classify(
                HttpResponse(code = 403, body = "<html>Request blocked by CloudFront. Access denied.</html>"),
            )

        assertEquals(ClaimOutcomeKind.Unknown, result.kind)
        assertTrue(result.message.orEmpty().contains("blocked"))
    }

    @Test
    fun `an empty-body 429 stays Unknown`() {
        val result = client.classify(HttpResponse(code = 429, body = ""))

        assertEquals(ClaimOutcomeKind.Unknown, result.kind)
    }

    @Test
    fun `a captcha gate is RequiresWeb`() {
        val result =
            client.classify(
                HttpResponse(code = 403, body = """{"error":"captcha required","reason":"captcha_required"}"""),
            )

        assertEquals(ClaimOutcomeKind.RequiresWeb, result.kind)
    }

    @Test
    fun `an agent_daily_cap window stays retryable with its next-eligible moment`() {
        val result =
            client.classify(
                HttpResponse(
                    code = 429,
                    body = """{"error":"agent cap reached","reason":"agent_daily_cap","details":{"nextEligibleAt":"2026-12-09T04:00:00Z"}}""",
                ),
            )

        // No definitive refusal reason → retryable with the SAME nonce, but
        // the server-mandated window survives for the follow-up scheduler.
        assertEquals(ClaimOutcomeKind.Unknown, result.kind)
        assertEquals(Instant.parse("2026-12-09T04:00:00Z").toEpochMilli(), result.nextEligibleAtEpochMs)
    }

    @Test
    fun `an RFC-1123 HTTP-date Retry-After parses to a non-negative delay`() {
        val inTwoMinutes =
            DateTimeFormatter.RFC_1123_DATE_TIME
                .withLocale(Locale.US)
                .format(ZonedDateTime.ofInstant(Instant.now().plusSeconds(120), ZoneOffset.UTC))
        val result =
            client.classify(
                HttpResponse(code = 429, body = """{"error":"slow down"}""", headers = mapOf("Retry-After" to inTwoMinutes)),
            )

        val delay = requireNotNull(result.retryAfterSeconds)
        assertTrue("expected about 120 s, got $delay s", delay in 0..180)
    }

    @Test
    fun `a past HTTP-date Retry-After saturates at zero`() {
        val result =
            client.classify(
                HttpResponse(
                    code = 429,
                    body = """{"error":"slow down"}""",
                    headers = mapOf("Retry-After" to "Sat, 01 Jan 2000 00:00:00 GMT"),
                ),
            )

        assertEquals(0L, result.retryAfterSeconds)
    }

    @Test
    fun `delay-seconds and ISO instant Retry-After still parse`() {
        val seconds = client.classify(HttpResponse(code = 429, body = "{}", headers = mapOf("Retry-After" to "90")))
        assertEquals(90L, seconds.retryAfterSeconds)

        val iso =
            client.classify(
                HttpResponse(
                    code = 429,
                    body = "{}",
                    headers = mapOf("Retry-After" to Instant.now().plusSeconds(90).toString()),
                ),
            )
        val delay = requireNotNull(iso.retryAfterSeconds)
        assertTrue("expected about 90 s, got $delay s", delay in 85..95)
    }

    @Test
    fun `a missing or unparsable Retry-After yields null`() {
        val missing = client.classify(HttpResponse(code = 429, body = "{}"))
        val garbage = client.classify(HttpResponse(code = 429, body = "{}", headers = mapOf("Retry-After" to "not-a-date")))

        assertNull(missing.retryAfterSeconds)
        assertNull(garbage.retryAfterSeconds)
    }

    @Test
    fun `the claim POST uses the advertised claimPath when provided`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"success":true,"amount":1,"txHash":"$txHash"}""")
                .build(),
        )
        try {
            val wired = FaucetClientV2(FlHttp(), faucetUrl = server.url("/").toString())

            val result = wired.claim(address = "5Test", nonce = "42", signatureHex = "0x" + "aa".repeat(64), claimPath = "/v2/testnet/agent-claims")

            assertEquals(ClaimOutcomeKind.Granted, result.kind)
            assertEquals("the server-advertised route wins", "/v2/testnet/agent-claims", server.takeRequest().url.encodedPath)
        } finally {
            server.close()
        }
    }

    @Test
    fun `the claim POST falls back to the official constant without an advertised path`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"success":true,"amount":1,"txHash":"$txHash"}""")
                .build(),
        )
        try {
            val wired = FaucetClientV2(FlHttp(), faucetUrl = server.url("/").toString())

            val result = wired.claim(address = "5Test", nonce = "42", signatureHex = "0x" + "aa".repeat(64))

            assertEquals(ClaimOutcomeKind.Granted, result.kind)
            assertEquals(FaucetClientV2.AGENT_CLAIM_PATH, server.takeRequest().url.encodedPath)
        } finally {
            server.close()
        }
    }
}
