package com.secretarrow.flgo.core.data.repo

import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.chain.AnnouncementClient
import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.data.db.AnnouncementDao
import com.secretarrow.flgo.core.data.db.AnnouncementEntity
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.AnnouncementSource
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import java.security.MessageDigest
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * [AnnouncementRepository] that polls the ecosystem announcement sources and
 * stores deduplicated rows in Room:
 * - DOCS — the docs.flop.network knowledge-base index (llms.txt). Every page
 *   becomes one row keyed by `docs:<url-slug>:<content-hash>`, so a page whose
 *   title or text changed appears as a NEW announcement while unchanged pages
 *   never re-alert; the row is dated with the fetch time (llms.txt carries no
 *   per-page timestamps).
 * - RELEASES — the flop-labs/network GitHub releases atom feed, keyed by the
 *   atom entry id and dated with the entry's `<updated>` timestamp.
 * - FAUCET — pool-state transitions from the faucet /limits snapshot
 *   (refilled / funds exhausted / refill pool empty), keyed per UTC day so a
 *   state is announced at most once per day.
 *
 * Each source is polled independently: a failing source never blocks the
 * others. Only rows whose id is not stored yet count as new — a refresh with
 * unchanged sources returns 0 — and existing rows are never rewritten, so a
 * seen announcement stays seen. The known set is built from the UNCAPPED
 * [AnnouncementDao.allIds] query: deriving it from the LIMIT-100
 * [AnnouncementDao.observeAll] window would re-upsert stable older ids with
 * seen=false on every refresh once the table outgrows the window — an endless
 * re-alert loop.
 */
@Singleton
class AnnouncementRepositoryImpl
    @Inject
    constructor(
        private val dao: AnnouncementDao,
        private val client: AnnouncementClient,
        private val bridge: FlCoreBridge,
    ) : AnnouncementRepository {
        override val announcements: Flow<List<Announcement>> =
            dao.observeAll().map { rows -> rows.map { it.toAnnouncement() } }

        override val unseenCount: Flow<Int> = dao.observeUnseenCount()

        override suspend fun markSeen() = dao.markAllSeen()

        override suspend fun refresh(): Int =
            withContext(Dispatchers.IO) {
                val knownIds = dao.allIds().toMutableSet()
                val lastFunded = dao.latestFunded()
                val now = System.currentTimeMillis()

                val fresh = mutableListOf<AnnouncementEntity>()
                runSource { client.fetchDocsPages() }?.forEach { page -> fresh += page.toEntity(now) }
                runSource { client.fetchReleases() }?.forEach { release -> fresh += release.toEntity(now) }
                runSource { bridge.faucetStatusV2() }?.let { snapshot -> fresh += faucetEvents(lastFunded, knownIds, snapshot, now) }

                val newRows = fresh.distinctBy { it.id }.filterNot { it.id in knownIds }
                if (newRows.isNotEmpty()) dao.upsertAll(newRows)
                newRows.size
            }

        // ------------------------------------------------------------------
        // Source → entity mappings
        // ------------------------------------------------------------------

        private fun AnnouncementClient.DocsPage.toEntity(nowEpochMs: Long): AnnouncementEntity =
            AnnouncementEntity(
                id = "docs:${docsSlug(url)}:${contentHash(title, description)}",
                source = AnnouncementSource.DOCS.name,
                title = "Docs updated: $title",
                summary = description,
                url = url,
                publishedAtEpochMs = nowEpochMs,
            )

        private fun AnnouncementClient.ReleaseEntry.toEntity(nowEpochMs: Long): AnnouncementEntity =
            AnnouncementEntity(
                id = id,
                source = AnnouncementSource.RELEASES.name,
                title = "Network release: $title",
                summary = "GitHub release $title — $id",
                url = url,
                publishedAtEpochMs = isoToEpochMs(updatedIso, fallbackEpochMs = nowEpochMs),
            )

        // ------------------------------------------------------------------
        // Faucet pool events
        // ------------------------------------------------------------------

        /**
         * Emits up to two FAUCET events for one snapshot: a funded-state
         * transition (the first observed state is recorded as the baseline)
         * and a same-day refill-pool exhaustion. Stable per-day ids dedupe
         * repeated alerts; [lastFunded] is the latest stored funded row
         * (uncapped query) and [knownIds] the uncapped set of already-stored
         * ids.
         */
        private fun faucetEvents(
            lastFunded: AnnouncementEntity?,
            knownIds: Set<String>,
            snapshot: FaucetStatusSnapshot,
            nowEpochMs: Long,
        ): List<AnnouncementEntity> {
            val events = mutableListOf<AnnouncementEntity>()
            val day = nowEpochMs / MILLIS_PER_DAY
            if (fundedStateOf(lastFunded) != snapshot.funded) {
                val funded = snapshot.funded
                events +=
                    AnnouncementEntity(
                        id = "$FAUCET_FUNDED_PREFIX$funded:$day",
                        source = AnnouncementSource.FAUCET.name,
                        title =
                            if (funded) {
                                "Faucet refilled — balance ${snapshot.balanceFlop} FLOP"
                            } else {
                                "Faucet funds exhausted — claims paused"
                            },
                        summary =
                            if (funded) {
                                "The faucet pool is funded with ${snapshot.balanceFlop} FLOP; signed agent claims are available again."
                            } else {
                                "The faucet pool is empty; claims are paused until the pool is refilled."
                            },
                        url = FlConstants.FAUCET_URL,
                        publishedAtEpochMs = nowEpochMs,
                    )
            }
            val refillExhaustedId = "$FAUCET_REFILL_EXHAUSTED_PREFIX$day"
            val refillPool = snapshot.refillPool
            if (refillPool != null && refillPool.remainingFlop <= 0 && refillExhaustedId !in knownIds) {
                events +=
                    AnnouncementEntity(
                        id = refillExhaustedId,
                        source = AnnouncementSource.FAUCET.name,
                        title = "Refill pool exhausted",
                        summary = "The faucet refill pool has no FLOP left; refills resume after the pool resets.",
                        url = FlConstants.FAUCET_URL,
                        publishedAtEpochMs = nowEpochMs,
                    )
            }
            return events
        }

        /** Boolean encoded in a `faucet:funded:<bool>:<day>` id (null for a foreign or legacy row). */
        private fun fundedStateOf(row: AnnouncementEntity?): Boolean? =
            row
                ?.id
                ?.split(":")
                ?.getOrNull(FUNDED_STATE_INDEX)
                ?.toBooleanStrictOrNull()

        // ------------------------------------------------------------------
        // Helpers
        // ------------------------------------------------------------------

        /** Runs one announcement source; a failure yields null so the other sources still run. */
        private suspend fun <T> runSource(block: suspend () -> T): T? =
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }

        private fun AnnouncementEntity.toAnnouncement(): Announcement =
            Announcement(
                id = id,
                // Only this repository writes rows; an unknown legacy value maps to DOCS.
                source = runCatching { AnnouncementSource.valueOf(source) }.getOrDefault(AnnouncementSource.DOCS),
                title = title,
                summary = summary,
                url = url,
                publishedAtEpochMs = publishedAtEpochMs,
                seen = seen,
            )

        /** URL slug of a docs page id: scheme dropped, full host + path, sanitized for a Room key. */
        private fun docsSlug(url: String): String =
            url
                .substringBefore('?')
                .substringAfter("://")
                .lowercase()
                .filter { it.isLetterOrDigit() || it == '-' || it == '.' || it == '/' }
                .ifBlank { "page" }

        /** Short stable digest of a docs page's text (first 10 hex chars of SHA-256). */
        private fun contentHash(
            title: String,
            description: String,
        ): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest("$title\n$description".toByteArray(Charsets.UTF_8))
                .take(5)
                .joinToString("") { byte -> "%02x".format(byte) }

        /** ISO-8601 (atom `<updated>`) → epoch ms; unparsable values fall back to the fetch time. */
        private fun isoToEpochMs(
            iso: String,
            fallbackEpochMs: Long,
        ): Long = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(fallbackEpochMs)

        companion object {
            private const val FAUCET_FUNDED_PREFIX = "faucet:funded:"

            private const val FAUCET_REFILL_EXHAUSTED_PREFIX = "faucet:refill-exhausted:"

            /** Index of the boolean inside `faucet:funded:<bool>:<day>`. */
            private const val FUNDED_STATE_INDEX = 2

            private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        }
    }
