package com.secretarrow.flgo.core.data.repo

import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AirdropTask
import com.secretarrow.flgo.core.data.model.ChatSession
import com.secretarrow.flgo.core.data.model.DidKey
import com.secretarrow.flgo.core.data.model.MinerInfo
import com.secretarrow.flgo.core.data.model.NetworkStats
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.core.data.model.WalletAccount
import kotlinx.coroutines.flow.Flow

/**
 * Wallet management. Seed phrases and per-account DID secrets are encrypted at
 * rest via CryptoVault (Android Keystore) — never in plain DataStore, never logged.
 */
interface WalletRepository {
    val accounts: Flow<List<WalletAccount>>
    val activeAccount: Flow<WalletAccount?>

    suspend fun createWallet(
        name: String,
        words: Int,
    ): WalletAccount

    suspend fun importWallet(
        name: String,
        mnemonic: String,
    ): WalletAccount

    suspend fun setActive(id: String)

    suspend fun delete(id: String)

    suspend fun revealMnemonic(id: String): String

    suspend fun refreshBalance(id: String): WalletAccount

    suspend fun getAccount(id: String): WalletAccount?

    /**
     * Per-account DID (ed25519 did:key) for the technocore signed lane,
     * created lazily and stored encrypted alongside the seed phrase. Each
     * wallet gets its own identity; the secret never leaves the vault.
     */
    suspend fun did(id: String): DidKey

    /** Signs [message] with the account DID secret (base64 Ed25519 signature). */
    suspend fun didSign(
        id: String,
        message: String,
    ): String

    /** Builds a signed technocore say-URL with the account DID. */
    suspend fun technocoreSayUrl(
        id: String,
        room: String,
        nick: String,
        text: String,
    ): String
}

/** Offline wallet activity log (Room) fed by balance polling and in-app events. */
interface ActivityRepository {
    /** Most recent events across all accounts (newest first). */
    val recent: Flow<List<com.secretarrow.flgo.core.data.db.ActivityEventEntity>>

    /** Events of one account (newest first). */
    fun forAccount(accountId: String): Flow<List<com.secretarrow.flgo.core.data.db.ActivityEventEntity>>

    suspend fun record(
        accountId: String,
        address: String,
        kind: String,
        detail: String,
        freeFlop: String?,
        nonce: Long?,
    )

    suspend fun faucetClaimCount(accountId: String): Int

    suspend fun clear(accountId: String)
}

/** Activity event kinds recorded in the Room log. */
object ActivityKinds {
    const val BALANCE_CHANGED = "BALANCE_CHANGED"
    const val NONCE_CHANGED = "NONCE_CHANGED"
    const val FAUCET_CLAIM = "FAUCET_CLAIM"
    const val TASK_DONE = "TASK_DONE"
    const val WALLET_CREATED = "WALLET_CREATED"
    const val WALLET_IMPORTED = "WALLET_IMPORTED"
}

/** Bundled airdrop task catalog + per-task progress. */
interface AirdropRepository {
    val tasks: Flow<List<AirdropTask>>
    val progress: Flow<Map<String, TaskState>>

    fun taskWithProgress(): Flow<List<Pair<AirdropTask, TaskState>>>

    suspend fun setDone(
        taskId: String,
        done: Boolean,
    )

    suspend fun doneCount(): Int
}

/** Network stats with disk cache + bundled fallback. */
interface StatsRepository {
    val cached: Flow<NetworkStats?>
    val leaderboard: Flow<List<MinerInfo>>

    suspend fun refresh(): NetworkStats
}

/** AI provider configs and chat sessions. API keys stored encrypted. */
interface AiRepository {
    val configs: Flow<List<AiProviderConfig>>
    val activeConfig: Flow<AiProviderConfig?>
    val sessions: Flow<List<ChatSession>>

    suspend fun saveConfig(config: AiProviderConfig)

    suspend fun deleteConfig(id: String)

    suspend fun setActiveConfig(id: String?)

    suspend fun newSession(): ChatSession

    suspend fun deleteSession(id: String)

    suspend fun send(
        sessionId: String,
        userMessage: String,
    ): ChatSession

    suspend fun testConfig(config: AiProviderConfig): Boolean
}

/** User settings. */
interface SettingsRepository {
    val settings: Flow<com.secretarrow.flgo.core.data.model.AppSettings>

    suspend fun update(transform: (com.secretarrow.flgo.core.data.model.AppSettings) -> com.secretarrow.flgo.core.data.model.AppSettings)
}
