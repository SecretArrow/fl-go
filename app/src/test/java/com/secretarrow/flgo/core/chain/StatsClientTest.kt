package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.net.FlHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stats client: live-shaped flopmesh + GPU CSV fixtures (same vectors as the Rust core). */
class StatsClientTest {
    private val minersFixture =
        """
        {
          "network": "testnet",
          "how": "take the first entry of the model you want",
          "indexerUrl": "https://flopmesh.com",
          "updatedAt": "2026-12-07T04:20:31.000Z",
          "head": 982870,
          "readyCount": 2,
          "data": [
            {"name":"m23","operator":"flopmesh","miner":"5HHZnQykL1Eq8WVmHgEwywso3TV4wrKrNMqPSJQ2xCM5fScy","endpoint":"https://m23.flopmesh.com","model":"qwen/qwen3-14b","modelHash":"0x4f8fcb14","ready":true,"gasPaused":false,"offerOnly":false,"waiting":0,"in_progress":1,"capacity_fits":true,"capacity_free_slots":31,"latencyMs":341,"minEscrowFlop":"1.50","recommendedEscrowFlop":"1.50","maxTurns":1024,"maxDurationSeconds":1200},
            {"name":"m39","operator":"flopmesh","miner":"5EcfXcmvyjTLbnkhA7cUUn4E1aZ3uM2F1pXjHkBq5tSxKVNP","endpoint":"https://m39.flopmesh.com","model":"qwen/qwen3-4b","modelHash":"0xf2a08aee","ready":true,"gasPaused":false,"offerOnly":false,"waiting":0,"in_progress":0,"capacity_fits":true,"capacity_free_slots":32,"latencyMs":498,"minEscrowFlop":30,"recommendedEscrowFlop":"30.0","maxTurns":32,"maxDurationSeconds":1200},
            {"name":"m15","operator":"flopmesh","miner":"5DkT9NnBXqDpTqLmLPoMDN89tWtGZ5CdwLJ1p5A6NqXG4xY2","model":"qwen/qwen3-4b","ready":false,"waiting":0,"in_progress":7,"capacity_fits":false,"capacity_free_slots":0,"latencyMs":120,"minEscrowFlop":"30.0"}
          ]
        }
        """.trimIndent()

    private val liveFixture =
        """
        {
          "updated": "2026-12-07T04:21:04.721Z",
          "head": 982870,
          "feeMultiplier": 781.666,
          "how": "take the first entry of the model you want",
          "indexerUrl": "https://flopmesh.com",
          "terms": {"min_escrow_flop": "1.5", "recommended_daily_grant_flop": "2.5", "max_model_len": 40960}
        }
        """.trimIndent()

    private val gpuCsvFixture =
        "collected_at,provider,gpu_class,status,best_price_usd_hr,price_usd_per_h100e_hr,known_units,known_h100e,gn_weight,gn_estimated,regions\n" +
            "2026-12-07 04:14:40.497,akash,a10,unknown,,,,,,,\n" +
            "2026-12-07 04:14:40.497,akash,a100,available,,,52,24.4857,0.47087904824851284,False,US\n" +
            "2026-12-07 04:14:40.497,aws,a100,available,,,40,1.308,0.5,False,\"US, EU\"\n" +
            "2026-12-07 04:14:40.497,azure,h100,available,,,10,0.0,0.9,True,US\n" +
            "2026-12-07 04:14:40.497,aws,a10,unknown,,,,,,,\n"

    @Test
    fun `parses the miners fixture including numeric minEscrow coercion`() {
        val client = StatsClient(FlHttp())
        val m = client.parseMiners(minersFixture)
        assertEquals(2, m.readyCount)
        assertEquals("2026-12-07T04:20:31.000Z", m.updatedAt)
        assertEquals(3, m.data.size)
        val m23 = m.data[0]
        assertEquals("m23", m23.name)
        assertTrue(m23.ready)
        assertEquals(1, m23.inProgress)
        assertEquals(341, m23.latencyMs)
        assertEquals("1.50", m23.minEscrowFlop)
        // numeric minEscrowFlop is coerced to a string
        assertEquals("30", m.data[1].minEscrowFlop)
    }

    @Test
    fun `parses the live fixture`() {
        val client = StatsClient(FlHttp())
        val l = client.parseLive(liveFixture)
        assertEquals(982870L, l.head)
        assertEquals(781.666, l.feeMultiplier!!, 1e-9)
        assertEquals("1.5", l.termsMinEscrowFlop)
        assertEquals("2.5", l.termsRecommendedDailyGrantFlop)
    }

    @Test
    fun `aggregation prefers live values and tolerates a missing GPU snapshot`() {
        val client = StatsClient(FlHttp())
        val miners = client.parseMiners(minersFixture)
        val live = client.parseLive(liveFixture)
        val stats = client.aggregate(miners, live, 25.7937 to 3)
        assertEquals(982870L, stats.headBlock)
        assertEquals(781.666, stats.feeMultiplier, 1e-9)
        assertEquals(2, stats.readyMiners)
        assertEquals("1.5", stats.minEscrowFlop)
        assertEquals("2.5", stats.recommendedDailyGrantFlop)
        assertEquals("2026-12-07T04:20:31.000Z", stats.updatedAt)
        assertEquals(25.7937, stats.gpusH100e!!, 1e-9)
        assertEquals(3, stats.gpuProviders)
        val noGpus = client.aggregate(miners, live, null)
        assertNull(noGpus.gpusH100e)
        assertNull(noGpus.gpuProviders)
    }

    @Test
    fun `leaderboard is ready-only and least-loaded first`() {
        val client = StatsClient(FlHttp())
        val board = client.leaderboardFrom(client.parseMiners(minersFixture))
        assertEquals(listOf("m39", "m23"), board.map { it.name }) // m39 (0 in progress) before m23 (1); m15 not ready → excluded
        assertTrue(board.all { it.ready })
    }

    @Test
    fun `readyCount falls back to counting ready entries`() {
        val client = StatsClient(FlHttp())
        val miners = client.parseMiners(minersFixture)
        val withoutCount = miners.copy(readyCount = null)
        assertEquals(2, client.aggregate(withoutCount, client.parseLive(liveFixture), null).readyMiners)
    }

    @Test
    fun `parses the GPU market CSV`() {
        val client = StatsClient(FlHttp())
        val (sum, providers) = client.parseGpuCsv(gpuCsvFixture)
        assertTrue(Math.abs(sum - 25.7937) < 1e-9)
        assertEquals(3, providers) // akash + aws + azure (aws rows deduplicated)
        assertThrows(IllegalStateException::class.java) { client.parseGpuCsv("") }
        assertThrows(IllegalStateException::class.java) { client.parseGpuCsv("a,b,c\n1,2,3\n") } // no provider column
    }

    @Test
    fun `malformed JSON surfaces a clear error`() {
        val client = StatsClient(FlHttp())
        assertThrows(IllegalStateException::class.java) { client.parseMiners("not json") }
        assertThrows(IllegalStateException::class.java) { client.parseLive("not json") }
    }
}
