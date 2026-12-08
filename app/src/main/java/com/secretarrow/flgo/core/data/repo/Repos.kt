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

    /** Batch creation: one UNIQUE BIP39 mnemonic per wallet; the active wallet is not changed. */
    suspend fun createWallets(
        count: Int,
        words: Int,
        namePrefix: String,
    ): List<WalletAccount>

    suspend fun importWallet(
        name: String,
        mnemonic: String,
    ): WalletAccount

    suspend fun setActive(id: String)

    suspend fun delete(id: String)

    suspend fun rename(
        id: String,
        name: String,
    )

    /** Number of stored wallets (cap enforcement is [MAX_WALLETS]). */
    suspend fun walletCount(): Int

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

    companion object {
        /** Hard cap on stored wallets (one seed phrase each). */
        const val MAX_WALLETS = 1000
    }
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

/** Bundled campaign catalog (official docs sources only, estimates labeled). */
interface CampaignRepository {
    val campaigns: Flow<List<com.secretarrow.flgo.core.data.model.Campaign>>
}

/**
 * Faucet v2: signed agent claims with typed outcomes, reconciliation of
 * ambiguous attempts, cooldown/eligibility tracking and pool monitoring.
 */
interface FaucetRepository {
    /** Last cached status snapshot (null until the first refresh). */
    val status: kotlinx.coroutines.flow.StateFlow<com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot?>

    suspend fun refreshStatus(): com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot

    /** Local, honest eligibility estimate for one wallet. */
    suspend fun claimEligibility(accountId: String): com.secretarrow.flgo.core.data.model.ClaimEligibility

    /**
     * Full claim pipeline for one wallet: chain check → eligibility → sign →
     * POST → persist record + wallet state → schedule follow-up. The caller is
     * the UI (explicit user action) or the background worker (opt-in auto-claim).
     */
    suspend fun claim(
        accountId: String,
        autoTriggered: Boolean = false,
    ): com.secretarrow.flgo.core.data.model.ClaimRecord

    /** Claim history of one wallet (newest first). */
    fun claimsFor(accountId: String): Flow<List<com.secretarrow.flgo.core.data.model.ClaimRecord>>

    /** Recent claims across all wallets (newest first, bounded). */
    fun recentClaims(): Flow<List<com.secretarrow.flgo.core.data.model.ClaimRecord>>

    /** Reconciles Unknown-outcome attempts by repeating the same nonce+signature. */
    suspend fun reconcile(): Int
}

/** Schedules one-shot faucet follow-ups (retry / readiness) — implemented in work/. */
interface FaucetRetryScheduler {
    /** Schedules a ready-check at [atEpochMs] (no-op when null or in the past). */
    fun scheduleReadyCheck(atEpochMs: Long?)

    /**
     * Schedules one one-shot reconciliation pass after [delayMs] (repeats the
     * SAME nonce+signature for still-Unknown claims). Default no-op so test
     * doubles only need to record what they care about.
     */
    fun scheduleReconcileCheck(delayMs: Long) {}
}

/** Detected ecosystem announcements (docs changes, releases, faucet events). */
interface AnnouncementRepository {
    val announcements: Flow<List<com.secretarrow.flgo.core.data.model.Announcement>>

    val unseenCount: Flow<Int>

    /** Fetches sources, stores new items, returns the number of new items. */
    suspend fun refresh(): Int

    suspend fun markSeen()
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
