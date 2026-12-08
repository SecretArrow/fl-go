package com.secretarrow.flgo.work

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.data.repo.AiRepository
import com.secretarrow.flgo.core.data.repo.AirdropRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.StatsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.notifications.NotificationTiming
import com.secretarrow.flgo.core.notifications.Notifier
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/** DataStore keys for the latest AI opportunity note shown on the Airdrop screen. */
object AiNoteKeys {
    val NOTE = stringPreferencesKey("ai_opportunity_note")
    val UPDATED_AT = longPreferencesKey("ai_opportunity_at")
}

/**
 * Reads the latest AI opportunity note (null when absent). Shared by the
 * worker (write) and the AirdropViewModel (read).
 */
object AiNoteStore {
    suspend fun save(
        dataStore: DataStore<Preferences>,
        note: String,
        atEpochMs: Long,
    ) {
        dataStore.edit { prefs ->
            prefs[AiNoteKeys.NOTE] = note
            prefs[AiNoteKeys.UPDATED_AT] = atEpochMs
        }
    }

    suspend fun read(dataStore: DataStore<Preferences>): Pair<String, Long>? =
        dataStore.data.first()[AiNoteKeys.NOTE]?.let { note ->
            note to (dataStore.data.first()[AiNoteKeys.UPDATED_AT] ?: 0L)
        }
}

/**
 * AI opportunity worker (periodic, network required, opt-in): asks the active
 * AI provider for the single best next participation action given live stats,
 * faucet status and task progress; stores the note for the Airdrop screen and
 * posts an alert when enabled and outside quiet hours.
 *
 * The AI never receives seed phrases or API-scoped permissions: the prompt is
 * read-only context, and the note is stored locally.
 */
@Suppress("LongParameterList")
@HiltWorker
class OpportunityWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val dataStore: DataStore<Preferences>,
        private val settingsRepo: SettingsRepository,
        private val aiRepo: AiRepository,
        private val airdropRepo: AirdropRepository,
        private val walletRepo: WalletRepository,
        private val statsRepo: StatsRepository,
        private val notifier: Notifier,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result =
            try {
                val note = collectNote() ?: return Result.success()
                AiNoteStore.save(dataStore, note.trim(), System.currentTimeMillis())
                notifier.postAiInsight(enabled = true)
                Result.success()
            } catch (_: FlCoreException) {
                Result.retry()
            } catch (_: Exception) {
                Result.failure()
            }

        /**
         * Builds the read-only participation context and asks the assistant for
         * the next best action; null when the agent is disabled or has no input.
         */
        private suspend fun collectNote(): String? {
            val prefs =
                runCatching { settingsRepo.settings.first() }.getOrNull()?.notifications
            if (prefs == null || !prefs.aiAlertsEnabled || NotificationTiming.isQuietHours(prefs)) {
                return null
            }
            if (aiRepo.activeConfig.first() == null) return null

            val stats = runCatching { statsRepo.refresh() }.getOrNull()
            val tasks = runCatching { airdropRepo.taskWithProgress().first() }.getOrDefault(emptyList())
            val account = runCatching { walletRepo.activeAccount.first() }.getOrNull()
            val remaining = tasks.filter { !it.second.done }.take(4).map { it.first.title }
            val prompt =
                buildString {
                    append("You are the FL Toolkit participation agent. ")
                    append("In at most 2 short sentences, name the single best next action ")
                    append("for the FLOP Network genesis airdrop given this status. ")
                    append("Never suggest buying FLOP (it does not exist yet) and never request seed phrases.\n")
                    append("Head block: ${stats?.headBlock ?: "unknown"}; ready miners: ${stats?.readyMiners ?: "unknown"}.\n")
                    append(
                        "Tasks done: ${tasks.count { it.second.done }} of ${tasks.size}; remaining: ${remaining.ifEmpty { listOf("none") }.joinToString("; ")}.\n",
                    )
                    if (account != null) {
                        append(
                            "Active wallet: ${account.address.take(10)}…, balance ${account.balance?.freeFlop ?: "0"} FLOP.\n",
                        )
                    } else {
                        append("No wallet yet.\n")
                    }
                }
            return aiRepo
                .send(
                    sessionId = ensureSession(),
                    userMessage = prompt,
                ).messages
                .last { it.role == AiRole.Assistant }
                .content
        }

        private suspend fun ensureSession(): String {
            val existing = aiRepo.sessions.first().firstOrNull()
            return existing?.id ?: aiRepo.newSession().id
        }

        companion object {
            const val UNIQUE_NAME = "opportunity_watch"
        }
    }
