package com.secretarrow.flgo.core.data.repo

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.ai.AiClient
import com.secretarrow.flgo.core.ai.AssistantToolContext
import com.secretarrow.flgo.core.ai.FaucetClaimPlan
import com.secretarrow.flgo.core.ai.ToolExecutor
import com.secretarrow.flgo.core.ai.ToolLoopMessage
import com.secretarrow.flgo.core.ai.ToolWallet
import com.secretarrow.flgo.core.ai.WalletOverview
import com.secretarrow.flgo.core.ai.assistantToolSpecs
import com.secretarrow.flgo.core.ai.buildFaucetClaimPlan
import com.secretarrow.flgo.core.crypto.CryptoVault
import com.secretarrow.flgo.core.data.db.ChatSessionDao
import com.secretarrow.flgo.core.data.db.ChatSessionEntity
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AiRole
import com.secretarrow.flgo.core.data.model.AirdropTask
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.ChatSession
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.GuideContent
import com.secretarrow.flgo.core.data.model.NetworkStats
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.feature.ai.AiContext
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * DataStore keys for the AI feature. [ACTIVE_CONFIG] ("ai_active_config") is shared
 * with [SettingsRepositoryImpl], which mirrors AppSettings.activeAiConfigId into it;
 * this key is the single source of truth for the active provider id.
 */
internal object AiRepoKeys {
    val CONFIGS = stringPreferencesKey("ai_configs")
    val SESSIONS = stringPreferencesKey("ai_sessions")
    val ACTIVE_CONFIG = stringPreferencesKey("ai_active_config")
}

/** {"enc":"<base64>"} wrapper marking an encrypted API key. */
@Serializable
private data class EncryptedApiKey(
    val enc: String,
)

/**
 * [AiRepository] persisting provider configs and chat sessions as JSON lists in
 * DataStore. API keys are encrypted with [CryptoVault] (Android Keystore envelope
 * encryption) and stored as {"enc":"<base64>"} wrappers inside the config JSON.
 *
 * A key that cannot be decrypted anymore (e.g. Keystore reset after a restore)
 * throws on read so the UI can ask the user to re-enter it. `send` builds the
 * FL Assistant system prompt through [AiContext] from the bundled guide, airdrop
 * progress, the active wallet and faucet status, then runs the chat:
 *
 * - with an injected [AiClient] (recommended DI wiring), a tool loop of at most
 *   [TOOL_LOOP_MAX_ITERATIONS] chat calls offers the read-only assistant tools,
 *   executes requested tools through [ToolExecutor] and feeds the results back
 *   as OpenAI "tool" messages. Tool exchanges stay transient — only the final
 *   assistant message is persisted, so [ChatSession] history (User/Assistant/
 *   System only) remains stable. The user turn is persisted BEFORE the network
 *   round-trip, so a failed or stopped generation never erases the question.
 *   A provider whose first-call rejection clearly targets the tool parameters
 *   is retried once WITHOUT tools, prefixed with [TOOLS_UNSUPPORTED_NOTE]; any
 *   other failure (bad model id, context overflow, …) propagates unchanged.
 *   The resent conversation history is capped to [TRANSCRIPT_BUDGET_CHARS]
 *   characters, dropping the oldest turns first.
 * - without an [AiClient] (null [toolClient]), the plain bridge chat is used —
 *   the pre-tools behavior, unchanged.
 *
 * The class also implements [AssistantToolContext] on top of the injected
 * repositories: every provider is a strictly read-only lookup; seeds, private
 * keys and DID secrets are structurally absent, and `prepare_faucet_claim`
 * returns a plan the user must confirm in the Wallet tab.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@Singleton
class AiRepositoryImpl
    @Inject
    constructor(
        private val bridge: FlCoreBridge,
        private val vault: CryptoVault,
        private val dataStore: DataStore<Preferences>,
        private val chatSessionDao: ChatSessionDao,
        private val walletRepo: WalletRepository,
        private val airdropRepo: AirdropRepository,
        private val faucetRepo: FaucetRepository,
        private val campaignRepo: CampaignRepository,
        private val statsRepo: StatsRepository,
        private val announcementRepo: AnnouncementRepository,
        @ApplicationContext context: Context,
        private val toolClient: AiClient? = null,
    ) : AiRepository,
        AssistantToolContext {
        private val appContext = context.applicationContext
        private var cachedGuide: GuideContent? = null
        private var guideLoaded = false

        override val configs: Flow<List<AiProviderConfig>> =
            dataStore.data.map { prefs ->
                decodeConfigs(prefs[AiRepoKeys.CONFIGS])
            }

        override val activeConfig: Flow<AiProviderConfig?> =
            dataStore.data.map { prefs ->
                prefs[AiRepoKeys.ACTIVE_CONFIG]?.let { activeId ->
                    decodeConfigs(prefs[AiRepoKeys.CONFIGS]).firstOrNull { it.id == activeId }
                }
            }

        override val sessions: Flow<List<ChatSession>> =
            chatSessionDao.observeAll().map { rows ->
                rows.map { decodeSession(it) }
            }

        override suspend fun saveConfig(config: AiProviderConfig) {
            dataStore.edit { prefs ->
                val current = decodeConfigs(prefs[AiRepoKeys.CONFIGS])
                val stored = config.copy(apiKey = encryptKey(config.apiKey))
                val updated =
                    if (current.any { it.id == config.id }) {
                        current.map { if (it.id == config.id) stored else it }
                    } else {
                        current + stored
                    }
                prefs[AiRepoKeys.CONFIGS] = json.encodeToString(updated)
                if (prefs[AiRepoKeys.ACTIVE_CONFIG] == null) {
                    prefs[AiRepoKeys.ACTIVE_CONFIG] = config.id
                }
            }
        }

        override suspend fun deleteConfig(id: String) {
            dataStore.edit { prefs ->
                val remaining = decodeConfigs(prefs[AiRepoKeys.CONFIGS]).filterNot { it.id == id }
                prefs[AiRepoKeys.CONFIGS] = json.encodeToString(remaining)
                if (prefs[AiRepoKeys.ACTIVE_CONFIG] == id) {
                    prefs.remove(AiRepoKeys.ACTIVE_CONFIG)
                }
            }
        }

        override suspend fun setActiveConfig(id: String?) {
            dataStore.edit { prefs ->
                if (id == null) {
                    prefs.remove(AiRepoKeys.ACTIVE_CONFIG)
                } else {
                    prefs[AiRepoKeys.ACTIVE_CONFIG] = id
                }
            }
        }

        override suspend fun newSession(): ChatSession {
            val session =
                ChatSession(
                    id = UUID.randomUUID().toString(),
                    title = "New chat",
                    createdAt = System.currentTimeMillis(),
                )
            saveSession(session)
            return session
        }

        override suspend fun deleteSession(id: String) {
            chatSessionDao.delete(id)
        }

        override suspend fun send(
            sessionId: String,
            userMessage: String,
        ): ChatSession =
            withContext(Dispatchers.IO) {
                val active =
                    currentActiveConfig()
                        ?: error("No AI provider configured")
                val session =
                    chatSessionDao.get(sessionId)?.let { decodeSession(it) }
                        ?: error("Chat session not found")
                val history = session.messages.filter { it.role != AiRole.System }
                val withUser =
                    session.copy(
                        title = if (history.isEmpty()) userMessage.take(48) else session.title,
                        messages = session.messages + AiMessage(role = AiRole.User, content = userMessage),
                    )
                // Persist the user turn BEFORE the network round-trip: a failed,
                // timed out or cancelled generation must never erase the question.
                saveSession(withUser)
                val systemPrompt = buildSystemPrompt()
                val cappedHistory = capTranscript(history)
                val answer =
                    when (val client = toolClient) {
                        null -> legacyChat(active, systemPrompt, cappedHistory, userMessage)
                        else -> chatWithToolLoop(client, active, systemPrompt, cappedHistory, userMessage)
                    }
                val updated =
                    withUser.copy(
                        messages = withUser.messages + AiMessage(role = AiRole.Assistant, content = answer),
                    )
                saveSession(updated)
                updated
            }

        override suspend fun testConfig(config: AiProviderConfig): Boolean = bridge.aiModels(config).isNotEmpty()

        // -------------------------------------------------------------------
        // AssistantToolContext — read-only lookups for the AI tools
        // -------------------------------------------------------------------

        override suspend fun faucetStatus(): FaucetStatusSnapshot? = faucetRepo.status.value

        override suspend fun walletOverview(): WalletOverview {
            val accounts = walletRepo.accounts.first()
            val activeId = walletRepo.activeAccount.first()?.id
            return WalletOverview(
                activeAccountId = activeId,
                wallets =
                    accounts.map { account ->
                        ToolWallet(
                            accountId = account.id,
                            name = account.name,
                            address = account.address,
                            freeFlop = account.balance?.freeFlop,
                            reservedFlop = account.balance?.reservedFlop,
                            claimState = account.claimState,
                        )
                    },
            )
        }

        override suspend fun taskProgress(): List<Pair<AirdropTask, TaskState>> = airdropRepo.taskWithProgress().first()

        override suspend fun campaigns(): List<Campaign> = campaignRepo.campaigns.first()

        override suspend fun guide(): GuideContent? = guideSnapshot()

        override suspend fun networkStats(): NetworkStats? = statsRepo.cached.first()

        override suspend fun claimHistory(accountId: String?): List<ClaimRecord> =
            if (accountId == null) {
                faucetRepo.recentClaims().first()
            } else {
                faucetRepo.claimsFor(accountId).first()
            }

        override suspend fun announcements(): List<Announcement> = announcementRepo.announcements.first()

        override suspend fun faucetClaimPlan(accountId: String): FaucetClaimPlan {
            val account = runCatching { walletRepo.getAccount(accountId) }.getOrNull()
            if (account == null) {
                return FaucetClaimPlan(
                    accountId = accountId,
                    eligible = false,
                    reason = "No wallet with this id — call get_wallet_overview for valid account ids.",
                    expectedKind = "unknown",
                )
            }
            return buildFaucetClaimPlan(account, faucetRepo.claimEligibility(accountId), faucetRepo.status.value)
        }

        // -------------------------------------------------------------------
        // Chat paths
        // -------------------------------------------------------------------

        /** Plain chat through the core bridge — the pre-tools behavior, unchanged. */
        private suspend fun legacyChat(
            active: AiProviderConfig,
            systemPrompt: String,
            history: List<AiMessage>,
            userMessage: String,
        ): String =
            bridge
                .aiChat(
                    active,
                    listOf(AiMessage(role = AiRole.System, content = systemPrompt)) +
                        history +
                        AiMessage(role = AiRole.User, content = userMessage),
                ).content

        /**
         * Tool-calling loop of at most [TOOL_LOOP_MAX_ITERATIONS] chat calls:
         * requested tools run through [ToolExecutor] (failures become tool error
         * JSON the model can react to) and the results are appended as OpenAI
         * "tool" messages. When the model keeps requesting tools, the last
         * assistant content is stored (or [TOOL_LOOP_CAP_NOTE] when blank).
         * Reasoning models that leave `content` null are answered from their
         * `reasoning_content` text; a final answer that is still blank throws
         * [AiEmptyAnswerException] instead of persisting an empty message.
         */
        private suspend fun chatWithToolLoop(
            client: AiClient,
            active: AiProviderConfig,
            systemPrompt: String,
            history: List<AiMessage>,
            userMessage: String,
        ): String {
            val executor = ToolExecutor(this)
            val tools = assistantToolSpecs()
            val transcript: MutableList<ToolLoopMessage> =
                buildList {
                    add(ToolLoopMessage.Plain(AiRole.System, systemPrompt))
                    history.forEach { add(ToolLoopMessage.Plain(it.role, it.content)) }
                    add(ToolLoopMessage.Plain(AiRole.User, userMessage))
                }.toMutableList()
            var lastContent = ""
            for (iteration in 0 until TOOL_LOOP_MAX_ITERATIONS) {
                val result =
                    try {
                        client.chatWithTools(active, transcript, tools)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (iteration == 0 && isToolsRejected(e)) {
                            return degradedChat(active, systemPrompt, history, userMessage)
                        }
                        throw e
                    }
                if (!result.hasToolCalls) return result.content.ifBlank { result.reasoning }
                lastContent = result.content.ifBlank { result.reasoning }
                if (iteration == TOOL_LOOP_MAX_ITERATIONS - 1) break
                transcript += ToolLoopMessage.AssistantToolCalls(result.content, result.toolCalls)
                result.toolCalls.forEach { call ->
                    transcript += ToolLoopMessage.ToolResult(call.id, executor.execute(call.name, call.arguments))
                }
            }
            return lastContent.ifBlank { TOOL_LOOP_CAP_NOTE }
        }

        /** One plain retry without tools, prefixed with the deterministic degradation note. */
        private suspend fun degradedChat(
            active: AiProviderConfig,
            systemPrompt: String,
            history: List<AiMessage>,
            userMessage: String,
        ): String = "$TOOLS_UNSUPPORTED_NOTE\n\n" + legacyChat(active, systemPrompt, history, userMessage)

        /**
         * True when the provider's first-call rejection clearly targets the
         * tool parameters: the HTTP status must indicate a request-shape
         * rejection (400/404/422) AND the response must call out tools,
         * tool_choice or an unknown/unsupported parameter. A plain 400
         * (context overflow) or 404 (bad model id) propagates unchanged so the
         * real error reaches the user instead of a silent tool-less degradation.
         */
        private fun isToolsRejected(error: Exception): Boolean {
            val message = error.message.orEmpty()
            if (!TOOLS_REJECT_STATUS_PATTERN.containsMatchIn(message)) return false
            return TOOLS_REJECT_BODY_PATTERN.containsMatchIn(message)
        }

        private suspend fun currentActiveConfig(): AiProviderConfig? {
            val prefs = dataStore.data.first()
            val activeId = prefs[AiRepoKeys.ACTIVE_CONFIG] ?: return null
            return decodeConfigs(prefs[AiRepoKeys.CONFIGS]).firstOrNull { it.id == activeId }
        }

        private suspend fun buildSystemPrompt(): String {
            val guide = guideSnapshot()
            val tasks =
                runCatching { airdropRepo.taskWithProgress().first() }
                    .getOrDefault(emptyList())
            val account = runCatching { walletRepo.activeAccount.first() }.getOrNull()
            // Prefer the cached snapshot: the bridge call costs a full HTTP
            // round-trip (up to the shared 60 s timeout) on every single send.
            val cachedFaucet = faucetRepo.status.value
            if (cachedFaucet != null) {
                return AiContext.buildSystemPrompt(guide, tasks, account, faucetSnapshot = cachedFaucet)
            }
            val faucet = runCatching { bridge.faucetStatus() }.getOrNull()
            return AiContext.buildSystemPrompt(guide, tasks, account, faucet = faucet)
        }

        private fun guideSnapshot(): GuideContent? {
            if (!guideLoaded) {
                cachedGuide = AiContext.loadGuide(appContext)
                guideLoaded = true
            }
            return cachedGuide
        }

        private suspend fun saveSession(session: ChatSession) {
            chatSessionDao.upsert(
                ChatSessionEntity(
                    id = session.id,
                    title = session.title,
                    createdAt = session.createdAt,
                    messagesJson = json.encodeToString(session.messages),
                ),
            )
        }

        private fun decodeSession(entity: ChatSessionEntity): ChatSession =
            ChatSession(
                id = entity.id,
                title = entity.title,
                createdAt = entity.createdAt,
                messages =
                    runCatching { json.decodeFromString<List<AiMessage>>(entity.messagesJson) }
                        .getOrDefault(emptyList()),
            )

        private fun decodeConfigs(raw: String?): List<AiProviderConfig> {
            if (raw.isNullOrBlank()) return emptyList()
            val stored =
                runCatching { json.decodeFromString<List<AiProviderConfig>>(raw) }
                    .getOrDefault(emptyList())
            return stored.map { it.copy(apiKey = decryptKey(it.apiKey)) }
        }

        private fun encryptKey(plainKey: String): String {
            if (plainKey.isBlank()) return plainKey
            val blob =
                Base64.encodeToString(
                    vault.encrypt(plainKey.toByteArray(Charsets.UTF_8)),
                    Base64.NO_WRAP,
                )
            return json.encodeToString(EncryptedApiKey(enc = blob))
        }

        private fun decryptKey(stored: String): String {
            if (!stored.trimStart().startsWith("{")) return stored
            val wrapper =
                runCatching { json.decodeFromString<EncryptedApiKey>(stored) }.getOrNull()
                    ?: return stored
            val blob =
                runCatching {
                    // java.util.Base64 is strict (any invalid character throws),
                    // unlike android.util.Base64 which can tolerate some input.
                    java.util.Base64
                        .getDecoder()
                        .decode(wrapper.enc)
                }.getOrNull()
                    ?: throw FlCoreException("Stored AI API key is malformed. Re-enter it in Settings.")
            return try {
                String(vault.decrypt(blob), Charsets.UTF_8)
            } catch (t: Throwable) {
                throw FlCoreException("Stored AI API key could not be decrypted. Re-enter it in Settings.")
            }
        }

        companion object {
            private val json = Json { ignoreUnknownKeys = true }

            /** Hard cap on chat calls per send when the model keeps requesting tools. */
            internal const val TOOL_LOOP_MAX_ITERATIONS = 3

            /**
             * Character budget for the conversation history resent with every
             * send (the system prompt and the newest user turn are always sent
             * on top): long chats otherwise overflow the provider context.
             */
            internal const val TRANSCRIPT_BUDGET_CHARS = 24_000

            /** Deterministic note stored when the provider cannot handle the tools field. */
            internal const val TOOLS_UNSUPPORTED_NOTE = "This model does not support tools — answering from context only."

            /** Deterministic answer when the tool loop hits its iteration cap with no text. */
            internal const val TOOL_LOOP_CAP_NOTE =
                "I stopped after 3 rounds of tool lookups. Ask a follow-up question and I will continue from there."

            /** HTTP statuses that mean the request shape itself was rejected. */
            private val TOOLS_REJECT_STATUS_PATTERN = Regex("HTTP (400|404|422)")

            /** Response markers that single out the tools/tool_choice parameters. */
            private val TOOLS_REJECT_BODY_PATTERN =
                Regex(
                    "tools?\\b|tool_choice|unknown parameter|unsupported parameter|not supported",
                    RegexOption.IGNORE_CASE,
                )

            /**
             * Caps [history] to the newest turns that fit [TRANSCRIPT_BUDGET_CHARS],
             * dropping the OLDEST turns first. The latest turn is always kept
             * even when it alone exceeds the budget; the system prompt and the
             * new user turn are added by the caller and never capped.
             */
            internal fun capTranscript(history: List<AiMessage>): List<AiMessage> {
                if (history.sumOf { it.content.length } <= TRANSCRIPT_BUDGET_CHARS) return history
                var budget = TRANSCRIPT_BUDGET_CHARS
                val kept = ArrayDeque<AiMessage>()
                for (message in history.asReversed()) {
                    if (message.content.length > budget && kept.isNotEmpty()) break
                    budget -= message.content.length
                    kept.addFirst(message)
                }
                return kept.toList()
            }
        }
    }
