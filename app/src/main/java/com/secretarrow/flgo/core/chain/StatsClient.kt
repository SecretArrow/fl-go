package com.secretarrow.flgo.core.chain

import com.secretarrow.flgo.core.net.FlHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Network stats: flopmesh.com indexers + gpus.flop.finance GPU market snapshot
 * (port of core/src/stats.rs).
 *
 * - `GET https://flopmesh.com/api/miners` → `{"readyCount":N,"data":[…]}`
 *   (miner entries mix camelCase and snake_case keys; `minEscrowFlop` may be
 *   a number or a string — coerced here).
 * - `GET https://flopmesh.com/live` → `{"head":N,"feeMultiplier":F,
 *   "terms":{"min_escrow_flop":"1.5","recommended_daily_grant_flop":"2.5"},…}`
 * - `GET https://gpus.flop.finance/api/snapshot.csv` → CSV with header
 *   `collected_at,provider,gpu_class,…,known_h100e,…`; sums `known_h100e`
 *   (skipping empty rows) and counts distinct providers. Best effort: a GPU
 *   failure never fails the stats call.
 */
class StatsClient(
    private val http: FlHttp,
    private val minersUrl: String = FlConstants.MINERS_URL,
    private val liveUrl: String = FlConstants.LIVE_URL,
    private val gpusSnapshotUrl: String = FlConstants.GPUS_SNAPSHOT_URL,
) {
    /** Aggregated network stats. */
    data class NetworkStats(
        val headBlock: Long,
        val feeMultiplier: Double,
        val readyMiners: Int,
        val minEscrowFlop: String,
        val recommendedDailyGrantFlop: String,
        val updatedAt: String?,
        val gpusH100e: Double?,
        val gpuProviders: Int?,
    )

    /** One ready miner on the public leaderboard. */
    data class MinerInfo(
        val name: String,
        val operator: String,
        val miner: String,
        val model: String,
        val ready: Boolean,
        val inProgress: Int,
        val latencyMs: Long,
        val minEscrowFlop: String,
    )

    internal data class MinersWire(
        val readyCount: Int?,
        val head: Long?,
        val updatedAt: String?,
        val data: List<MinerInfo>,
    )

    internal data class LiveWire(
        val head: Long?,
        val feeMultiplier: Double?,
        val updated: String?,
        val termsMinEscrowFlop: String?,
        val termsRecommendedDailyGrantFlop: String?,
    )

    /** Aggregates flopmesh /api/miners + /live (+ gpus snapshot, best effort). */
    fun networkStats(): NetworkStats {
        val miners = parseMiners(http.getText(minersUrl))
        val live = parseLive(http.getText(liveUrl))
        // The GPU market CSV is best effort — its failure must not fail stats.
        val gpus =
            try {
                parseGpuCsv(http.getText(gpusSnapshotUrl))
            } catch (_: Exception) {
                null
            }
        return aggregate(miners, live, gpus)
    }

    /** Top ready miners (leaderboard), least-loaded first. */
    fun leaderboard(): List<MinerInfo> = leaderboardFrom(parseMiners(http.getText(minersUrl)))

    internal fun parseMiners(text: String): MinersWire {
        val v =
            try {
                Json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                error("invalid /api/miners JSON: ${e.message}")
            }
        val data =
            (v["data"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { entry ->
                    val m = entry as? JsonObject ?: return@mapNotNull null
                    MinerInfo(
                        name = m.str("name").orEmpty(),
                        operator = m.str("operator").orEmpty(),
                        miner = m.str("miner").orEmpty(),
                        model = m.str("model").orEmpty(),
                        ready = m.boolOrNull("ready") ?: false,
                        inProgress = (m.longOrNull("in_progress") ?: m.longOrNull("inProgress"))?.toInt() ?: 0,
                        latencyMs = m.longOrNull("latencyMs") ?: 0,
                        minEscrowFlop = m.numStr("minEscrowFlop"),
                    )
                }.orEmpty()
        return MinersWire(
            readyCount = v.longOrNull("readyCount")?.toInt(),
            head = v.longOrNull("head"),
            updatedAt = v.str("updatedAt") ?: v.str("updated_at"),
            data = data,
        )
    }

    internal fun parseLive(text: String): LiveWire {
        val v =
            try {
                Json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                error("invalid /live JSON: ${e.message}")
            }
        val terms = v.obj("terms")
        return LiveWire(
            head = v.longOrNull("head"),
            feeMultiplier = v.doubleOrNull("feeMultiplier"),
            updated = v.str("updated"),
            termsMinEscrowFlop = terms.numStrOrNull("min_escrow_flop"),
            termsRecommendedDailyGrantFlop = terms.numStrOrNull("recommended_daily_grant_flop"),
        )
    }

    internal fun aggregate(
        miners: MinersWire,
        live: LiveWire,
        gpus: Pair<Double, Int>?,
    ): NetworkStats =
        NetworkStats(
            headBlock = live.head ?: miners.head ?: 0,
            feeMultiplier = live.feeMultiplier ?: 0.0,
            readyMiners = miners.readyCount ?: miners.data.count { it.ready },
            minEscrowFlop = live.termsMinEscrowFlop ?: "0",
            recommendedDailyGrantFlop = live.termsRecommendedDailyGrantFlop ?: "0",
            updatedAt = miners.updatedAt ?: live.updated,
            gpusH100e = gpus?.first,
            gpuProviders = gpus?.second,
        )

    internal fun leaderboardFrom(miners: MinersWire): List<MinerInfo> =
        miners.data
            .filter { it.ready }
            .sortedWith(compareBy({ it.inProgress }, { it.latencyMs }, { it.name }))

    /** GPU market snapshot: (sum of known_h100e, distinct providers). */
    fun gpuSnapshot(): Pair<Double, Int> = parseGpuCsv(http.getText(gpusSnapshotUrl))

    /** Parses the snapshot CSV (quote-aware, header-driven column lookup). */
    internal fun parseGpuCsv(text: String): Pair<Double, Int> {
        val lines = text.lines()
        val header = lines.firstOrNull() ?: error("empty GPU snapshot CSV")
        val cols = splitCsvLine(header)
        val idxProvider =
            cols
                .indexOfFirst { it.trim() == "provider" }
                .takeIf { it >= 0 } ?: error("GPU snapshot CSV has no provider column")
        val idxH100e =
            cols
                .indexOfFirst { it.trim() == "known_h100e" }
                .takeIf { it >= 0 } ?: error("GPU snapshot CSV has no known_h100e column")
        var sum = 0.0
        val providers = sortedSetOf<String>()
        for (line in lines.drop(1)) {
            val row = splitCsvLine(line)
            if (line.trim().isEmpty() || row.size <= maxOf(idxProvider, idxH100e)) continue
            val provider = row[idxProvider].trim()
            if (provider.isNotEmpty()) providers.add(provider)
            // Empty known_h100e cells (the common case) are skipped.
            val parsed = row[idxH100e].trim().toDoubleOrNull()
            if (parsed != null) sum += parsed
        }
        return sum to providers.size
    }

    /** Minimal CSV line splitter (handles quoted fields containing commas). */
    internal fun splitCsvLine(line: String): List<String> {
        val cols = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (c in line) {
            when {
                c == '"' -> inQuotes = !inQuotes
                c == ',' && !inQuotes -> {
                    cols.add(cur.toString())
                    cur.setLength(0)
                }

                else -> cur.append(c)
            }
        }
        cols.add(cur.toString())
        return cols
    }
}
