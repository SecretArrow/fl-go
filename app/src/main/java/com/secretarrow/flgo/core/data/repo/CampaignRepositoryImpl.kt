package com.secretarrow.flgo.core.data.repo

import android.content.Context
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.CampaignPhase
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.core.data.model.TaskLink
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * [CampaignRepository] with the campaign catalog bundled in
 * assets/campaigns.json (same content as docs/content/campaigns.json —
 * official-docs facts only, community estimates labeled `estimate: true`).
 *
 * The catalog is loaded exactly once (mutex + cache) and a read or parse
 * failure degrades silently to an empty catalog, mirroring
 * [AirdropRepositoryImpl]: the airdrop tab keeps working offline or after a
 * bad bundle. The JSON source itself is a constructor parameter, so tests can
 * inject a small inline string instead of the asset.
 *
 * Wire-format notes:
 * - `status`/`phase` are the enum names; unknown values fall back to
 *   Active/Unscored rather than failing the whole catalog.
 * - `checklistTaskIds` must reference ids that exist in assets/tasks.json
 *   (enforced by the bundled-content test, not filtered at runtime).
 * - `keyDates` carry a per-entry `estimate` flag. The model's [TaskLink] has
 *   no estimate field, so an estimated key date keeps its honesty marker by
 *   appending " (estimate)" to its label, and the campaign-level
 *   [Campaign.estimate] flag is derived as `estimate || any key date
 *   estimated`.
 */
@Singleton
class CampaignRepositoryImpl
    internal constructor(
        private val loadCampaignsJson: suspend () -> String,
    ) : CampaignRepository {
        /**
         * Production entry point: reads the bundled assets/campaigns.json
         * (UTF-8) on the IO dispatcher.
         */
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(
            loadCampaignsJson = {
                withContext(Dispatchers.IO) {
                    context.assets
                        .open(CAMPAIGNS_ASSET)
                        .bufferedReader()
                        .use { it.readText() }
                }
            },
        )

        private val campaignsMutex = Mutex()

        @Volatile
        private var campaignsCache: List<Campaign>? = null

        override val campaigns: Flow<List<Campaign>> = flow { emit(loadCampaignsOnce()) }

        private suspend fun loadCampaignsOnce(): List<Campaign> {
            campaignsCache?.let { return it }
            return campaignsMutex.withLock {
                campaignsCache ?: loadAndParse().also { campaignsCache = it }
            }
        }

        /** Reads + parses the injected JSON source; failures degrade to emptyList. */
        private suspend fun loadAndParse(): List<Campaign> =
            runCatching {
                json
                    .decodeFromString<CampaignsFile>(loadCampaignsJson())
                    .campaigns
                    .filter { it.id.isNotBlank() }
                    .map { it.toCampaign() }
            }.getOrDefault(emptyList())

        companion object {
            private const val CAMPAIGNS_ASSET = "campaigns.json"
            private val json = Json { ignoreUnknownKeys = true }
        }
    }

// ---------------------------------------------------------------------------
// Wire format of assets/campaigns.json
// ---------------------------------------------------------------------------

@Serializable
private data class KeyDateFile(
    val label: String = "",
    val url: String = "",
    val estimate: Boolean = false,
)

@Serializable
private data class CampaignFile(
    val id: String,
    val title: String = "",
    val status: String = "Active",
    val phase: String = "Unscored",
    val summary: String = "",
    val detail: String? = null,
    val sourceUrl: String = "",
    val sourceLabel: String = "",
    val checklistTaskIds: List<String> = emptyList(),
    val rewardSummary: String? = null,
    val keyDates: List<KeyDateFile> = emptyList(),
    val estimate: Boolean = false,
) {
    fun toCampaign() =
        Campaign(
            id = id,
            title = title,
            // Status strings are exactly "Active" / "Upcoming" / "Completed".
            status = runCatching { CampaignStatus.valueOf(status) }.getOrDefault(CampaignStatus.Active),
            // Phase strings are exactly "Unscored" / "Scored" / "Completed".
            phase = runCatching { CampaignPhase.valueOf(phase) }.getOrDefault(CampaignPhase.Unscored),
            summary = summary,
            detail = detail,
            sourceUrl = sourceUrl,
            sourceLabel = sourceLabel,
            checklistTaskIds = checklistTaskIds.filter { it.isNotBlank() },
            rewardSummary = rewardSummary,
            keyDates =
                keyDates
                    .filter { it.label.isNotBlank() && it.url.isNotBlank() }
                    .map { date ->
                        TaskLink(
                            label = if (date.estimate) "${date.label} (estimate)" else date.label,
                            url = date.url,
                        )
                    },
            // A campaign that contains any estimated key date is itself labeled
            // as an estimate (honest UI badge), on top of the authored flag.
            estimate = estimate || keyDates.any { it.estimate },
        )
}

@Serializable
private data class CampaignsFile(
    val updatedAt: String? = null,
    val campaigns: List<CampaignFile> = emptyList(),
)
