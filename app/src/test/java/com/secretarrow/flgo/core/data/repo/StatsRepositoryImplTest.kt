package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.networkError
import com.secretarrow.flgo.testing.newTestDataStore
import com.secretarrow.flgo.testing.testMinerInfo
import com.secretarrow.flgo.testing.testNetworkStats
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [StatsRepositoryImpl] with a fake bridge, the real bundled stats_fallback.json asset
 * and a fresh Preferences DataStore per test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StatsRepositoryImplTest {
    private lateinit var bridge: FakeFlCoreBridge
    private lateinit var repo: StatsRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        bridge = FakeFlCoreBridge()
        repo = StatsRepositoryImpl(bridge, context, newTestDataStore("stats"))
    }

    /** headBlock as written in the bundled stats_fallback.json asset. */
    private fun bundledHeadBlock(): Long = bundledAsset()["headBlock"]!!.jsonPrimitive.long

    /** readyMiners as written in the bundled stats_fallback.json asset. */
    private fun bundledReadyMiners(): Int = bundledAsset()["readyMiners"]!!.jsonPrimitive.int

    private fun bundledAsset(): JsonObject {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val text =
            context
                .assets
                .open("stats_fallback.json")
                .bufferedReader()
                .use { it.readText() }
        return Json.parseToJsonElement(text).jsonObject
    }

    @Test
    fun `refresh persists fresh stats and leaderboard`() =
        runTest {
            bridge.networkStatsResult = testNetworkStats(headBlock = 1_000_001)
            bridge.leaderboardResult = listOf(testMinerInfo("miner-1"), testMinerInfo("miner-2"))

            val fresh = repo.refresh()

            assertEquals(1_000_001L, fresh.headBlock)
            assertEquals(fresh, repo.cached.first())
            assertEquals(2, repo.leaderboard.first().size)
            assertEquals("2026-12-07T00:00:00Z", repo.cached.first()?.updatedAt)
        }

    @Test
    fun `refresh with no cache falls back to the bundled snapshot`() =
        runTest {
            bridge.networkStatsError = networkError()

            val fallback = repo.refresh()

            // Bundled snapshot: assets/stats_fallback.json — the assertions
            // derive from the asset itself so content refreshes never break
            // this test; the degraded shape (updatedAt = null to mark it
            // stale, no GPU data, empty leaderboard) stays pinned.
            assertEquals(bundledHeadBlock(), fallback.headBlock)
            assertEquals(bundledReadyMiners(), fallback.readyMiners)
            assertEquals(0.0, fallback.feeMultiplier, 0.0)
            assertEquals("0", fallback.minEscrowFlop)
            assertEquals("0", fallback.recommendedDailyGrantFlop)
            assertNull(fallback.updatedAt)
            assertNull(fallback.gpusH100e)
            assertNull(fallback.gpuProviders)
            assertEquals(fallback, repo.cached.first())
            assertTrue(repo.leaderboard.first().isEmpty())
        }

    @Test
    fun `refresh with a cache rethrows the network error and keeps the cache`() =
        runTest {
            bridge.networkStatsResult = testNetworkStats(headBlock = 555)
            repo.refresh() // populate the cache

            bridge.networkStatsError = networkError()

            var thrown = false
            try {
                repo.refresh()
            } catch (expected: java.io.IOException) {
                thrown = true
            }
            assertTrue("refresh should rethrow the network error when a cache exists", thrown)
            assertEquals(555L, repo.cached.first()?.headBlock)
        }

    @Test
    fun `a failing leaderboard never fails the stats refresh and keeps old miners`() =
        runTest {
            bridge.networkStatsResult = testNetworkStats(headBlock = 1)
            bridge.leaderboardResult = listOf(testMinerInfo("old-miner"))
            repo.refresh()

            bridge.networkStatsResult = testNetworkStats(headBlock = 2)
            bridge.leaderboardError = networkError()
            val fresh = repo.refresh()

            assertEquals(2L, fresh.headBlock)
            assertEquals(2L, repo.cached.first()?.headBlock)
            assertEquals(listOf("old-miner"), repo.leaderboard.first().map { it.name })
        }
}
