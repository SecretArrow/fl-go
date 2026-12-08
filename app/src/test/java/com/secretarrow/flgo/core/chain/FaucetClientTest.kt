package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.net.FlHttp
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Faucet client: live-shaped /limits fixture, captcha fallback policy, cooldown math. */
class FaucetClientTest {
    /** Live-shaped /limits payload (captured from https://faucet.flop.network/limits on 2026-12-07). */
    private val limitsFixture =
        """
        {
          "network": "testnet",
          "faucet": {
            "status": "open",
            "signer": "5CcDr5BcVWGqdyk7EK3S43PPd4E1yTFHPMGjtjqvRLttgXtw",
            "funded": true,
            "balanceFlop": "75880346.0",
            "minBalanceFlop": "5000",
            "dailyCap": {
              "limitFlop": "55000000.0",
              "usedFlop": "1075421.25",
              "remainingFlop": "53924578.75",
              "window": "rolling_24h",
              "nextFreeAt": null
            },
            "pendingGrants": 104,
            "agent": {
              "pools": {
                "ordinaryStarter": {"limitFlop": "4900000.0", "usedFlop": "780000.0", "remainingFlop": "4120000.0", "nextFreeAt": null}
              },
              "minimumRefillSpendFlop": "1.0",
              "chatStarter": {"sitekey": "0x4AAA000000000000000000000000000000000000", "available": true},
              "grantFlop": 1,
              "claimPath": "/v1/testnet/agent-claims",
              "refillFlop": 10,
              "rolling24HourCapFlop": 10,
              "rewardGuidance": "see docs",
              "cooldownSeconds": 86400,
              "rolloverRequiresSpend": true
            },
            "perClient": {"ipGrantsPerDay": 3, "ipRangeGrantsPerDay": 20, "ipCooldownSeconds": 86400}
          },
          "signingHeld": false,
          "asOf": "2026-12-07T04:19:22.789Z",
          "stale": false
        }
        """.trimIndent()

    /** The live endpoint grew `anonymous`/`linked` blocks (Dec 2027); the parser must stay tolerant. */
    private val limitsWithNewBlocks =
        """
        {
          "faucet": {
            "status": "open",
            "dailyCap": {"limitFlop": "55000000.0", "usedFlop": "1", "remainingFlop": "54999999.0"},
            "agent": {"grantFlop": 2, "cooldownSeconds": 86400, "minimumRefillSpendFlop": "0.5",
              "anonymous": {"grantFlop": 1, "cooldownSeconds": 86400},
              "linked": {"grantFlop": 2, "cooldownSeconds": 43200}},
            "balanceFlop": "75880346.0"
          },
          "stale": false
        }
        """.trimIndent()

    @Test
    fun `parses the live limits fixture`() {
        val client = FaucetClient(FlHttp(), faucetUrl = "https://faucet.example")
        val s = client.parseLimits(limitsFixture)
        assertEquals("open", s.status)
        assertEquals("75880346.0", s.balanceFlop)
        assertEquals("1075421.25", s.dailyCapUsedFlop)
        assertEquals("55000000.0", s.dailyCapLimitFlop)
        assertEquals("53924578.75", s.dailyCapRemainingFlop)
        assertEquals("1", s.grantFlop) // number → string coercion
        assertEquals("10", s.refillFlop)
        assertEquals("10", s.rolling24hCapFlop)
        assertEquals("1.0", s.minimumRefillSpendFlop)
        assertTrue(s.chatStarterAvailable)
        assertEquals(86400, s.cooldownSeconds)
        assertEquals("/v1/testnet/agent-claims", s.claimPath)
        assertEquals("https://faucet.example", s.faucetUrl)
    }

    @Test
    fun `tolerates the newer anonymous and linked blocks`() {
        val client = FaucetClient(FlHttp(), faucetUrl = "https://faucet.example")
        val s = client.parseLimits(limitsWithNewBlocks)
        assertEquals("open", s.status)
        assertEquals("1", s.dailyCapUsedFlop)
        assertEquals("2", s.grantFlop)
        assertEquals("0.5", s.minimumRefillSpendFlop)
        assertEquals(86400, s.cooldownSeconds)
    }

    @Test
    fun `claim success payloads parse and errors fall back to the web faucet`() {
        val client = FaucetClient(FlHttp(), faucetUrl = "https://faucet.example")
        val granted = client.parseClaimSuccess("""{"granted":true,"amountFlop":25}""")
        assertTrue(granted.granted)
        assertFalse(granted.requiresWeb)
        assertEquals("25", granted.amountFlop)
        val granted2 = client.parseClaimSuccess("""{"ok":true,"amount":"12.5"}""")
        assertTrue(granted2.granted)
        assertEquals("12.5", granted2.amountFlop)
        // Unparsable 2xx body still counts as granted (amount unknown).
        val html = client.parseClaimSuccess("<html>ok</html>")
        assertTrue(html.granted)
        assertNull(html.amountFlop)
        val error = client.parseClaimSuccess("""{"error":"captcha required"}""")
        assertFalse(error.granted)
        assertTrue(error.requiresWeb)
        assertEquals("https://faucet.example", error.url)
        assertTrue(error.message.contains("captcha"))
    }

    @Test
    fun `full claim path over the wire and invalid address rejection`() {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse
                .Builder()
                .code(403)
                .body("""{"error":"captcha"}""")
                .build(),
        )
        server.enqueue(
            MockResponse
                .Builder()
                .code(200)
                .body("""{"granted":true,"amountFlop":10,"message":"dripped"}""")
                .build(),
        )
        try {
            val client = FaucetClient(FlHttp(), faucetUrl = server.url("/").toString())
            val fallback = client.claim("5CcDr5BcVWGqdyk7EK3S43PPd4E1yTFHPMGjtjqvRLttgXtw")
            assertFalse(fallback.granted)
            assertTrue(fallback.requiresWeb)
            assertTrue(fallback.message.contains("HTTP 403"))
            val granted = client.claim("5CcDr5BcVWGqdyk7EK3S43PPd4E1yTFHPMGjtjqvRLttgXtw")
            assertTrue(granted.granted)
            assertEquals("10", granted.amountFlop)
            assertEquals("dripped", granted.message)
            // A malformed SS58 address fails fast instead of hitting the endpoint.
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                client.claim("not-an-address")
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun `cooldown math is saturating`() {
        val client = FaucetClient(FlHttp())
        assertEquals(86400, client.cooldownRemaining(86400, 1765080000, 1765080000))
        assertEquals(82800, client.cooldownRemaining(86400, 1765080000, 1765083600))
        assertEquals(0, client.cooldownRemaining(86400, 1765080000, 1765166400))
        assertEquals(0, client.cooldownRemaining(86400, 1765080000, 1765166401))
        assertEquals(0, client.cooldownRemaining(0, 1765080000, 1765080000))
        // A claim timestamped in the future (clock skew) never overflows.
        assertEquals(160, client.cooldownRemaining(60, 1765080100, 1765080000))
    }
}
