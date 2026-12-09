package com.secretarrow.flgo.core.data.model

import kotlinx.serialization.Serializable

/** Core/chain metadata reported by the Rust core. */
@Serializable
data class CoreVersion(
    val version: String,
    val network: String,
    val chain: String,
    val ss58Format: Int,
    val tokenSymbol: String,
    val tokenDecimals: Int,
)

/** On-chain balance of one address (decimal strings to avoid float loss). */
@Serializable
data class AccountBalance(
    val address: String,
    val freeFlop: String,
    val reservedFlop: String,
    val nonce: Long,
)

/** Live faucet status summarized from https://faucet.flop.network/limits. */
@Serializable
data class FaucetStatus(
    val status: String,
    val balanceFlop: String,
    val dailyCapUsedFlop: String,
    val dailyCapLimitFlop: String,
    val dailyCapRemainingFlop: String,
    val grantFlop: String,
    val refillFlop: String,
    val rolling24hCapFlop: String,
    val minimumRefillSpendFlop: String,
    val chatStarterAvailable: Boolean,
    val chatStarterUrl: String?,
    val cooldownSeconds: Long,
    val faucetUrl: String,
)

/** Result of trying to claim from the faucet. */
@Serializable
data class FaucetClaimResult(
    val granted: Boolean,
    val amountFlop: String?,
    val requiresWeb: Boolean,
    val url: String,
    val message: String,
)

// ---------------------------------------------------------------------------
// Faucet v2 — signed agent claims (official @flop-labs/sdk contract)
// ---------------------------------------------------------------------------

/** Classified outcome of a signed agent-claim attempt. */
@Serializable
enum class ClaimOutcomeKind {
    /** 2xx with a well-formed success payload (still verify on-chain later). */
    Granted,

    /** Definitive refusal or a client-side validation failure. */
    Refused,

    /** Ambiguous (timeout / 5xx without a definitive reason): reconcile the
     * SAME address+nonce+signature, never a fresh nonce. */
    Unknown,

    /** Captcha-gated pool: the official web faucet must complete this flow. */
    RequiresWeb,
}

/** One rolling faucet pool (starter / refill / chat starter). */
@Serializable
data class FaucetPoolSnapshot(
    val limitFlop: Long,
    val usedFlop: Long,
    val remainingFlop: Long,
    val nextFreeAtEpochMs: Long? = null,
)

/** Per-client (IP) limits advertised by the faucet. */
@Serializable
data class FaucetPerClientSnapshot(
    val ipGrantsPerDay: Int,
    val ipRangeGrantsPerDay: Int,
    val ipCooldownSeconds: Long,
)

/** Live faucet status from GET /limits (+ /health), summarized. */
@Serializable
data class FaucetStatusSnapshot(
    val status: String,
    val funded: Boolean,
    val balanceFlop: Long,
    val minBalanceFlop: Long,
    val dailyCapLimitFlop: Long,
    val dailyCapUsedFlop: Long,
    val dailyCapRemainingFlop: Long,
    val grantFlop: Long,
    val refillFlop: Long,
    val rolling24hCapFlop: Long,
    val minimumRefillSpendFlop: Double,
    val cooldownSeconds: Long,
    val pendingGrants: Int,
    val chatStarterAvailable: Boolean,
    val chatStarterSitekey: String? = null,
    val ordinaryStarterPool: FaucetPoolSnapshot? = null,
    val refillPool: FaucetPoolSnapshot? = null,
    val chatStarterPool: FaucetPoolSnapshot? = null,
    val perClient: FaucetPerClientSnapshot? = null,
    val asOfEpochMs: Long,
    /** When the SHARED faucet budget (faucet.dailyCap) frees up again; null while open. */
    val dailyCapNextFreeAtEpochMs: Long? = null,
    /** True when a refill grant is only paid after the previous grant was spent on inference. */
    val rolloverRequiresSpend: Boolean? = null,
    /** The official signed agent-claim route advertised by the faucet. */
    val claimPath: String? = null,
    /** SS58 address of the faucet signer (faucet.signer). */
    val faucetSigner: String? = null,
    /** True when the faucet's claim indexer is caught up with the chain. */
    val indexerReady: Boolean? = null,
    /** Asynchronous claim queue depth: claims waiting to be paid (null when not advertised). */
    val queueWaiting: Int? = null,
    /** Asynchronous claim queue capacity (null when not advertised). */
    val queueCapacity: Int? = null,
    /** False while the claim queue refuses new work (null when not advertised). */
    val queueAccepting: Boolean? = null,
    /** True while the faucet holds new grants for safety (root `signingHeld`). */
    val signingHeld: Boolean? = null,
)

/** Faucet chain identity from GET /chain; verified before any claim is signed. */
@Serializable
data class FaucetChainInfo(
    val network: String,
    val chain: String,
    val genesisHash: String,
    val caip2: String? = null,
    val ss58Format: Int,
    val decimals: Int,
    val tokenSymbol: String,
    val rpc: String,
    val faucetBotDid: String? = null,
    val faucetBotRoom: String? = null,
    /** True when the faucet speaks the 0.16.1+ asynchronous receipt protocol. */
    val asyncClaims: Boolean? = null,
)

/** Transport-level result of one signed claim POST (no persistence fields). */
@Serializable
data class FaucetClaimV2Result(
    val kind: ClaimOutcomeKind,
    val amountFlop: Long? = null,
    val txHash: String? = null,
    val transferStatus: String? = null,
    /** Grant tier reported by the faucet on success (e.g. "anon_agent"). */
    val tier: String? = null,
    val reason: String? = null,
    val action: String? = null,
    val message: String? = null,
    val retryAfterSeconds: Long? = null,
    val nextEligibleAtEpochMs: Long? = null,
    val nextFreeAtEpochMs: Long? = null,
    val rewardGuidance: String? = null,
    val inferenceSpendUrl: String? = null,
    val httpStatus: Int? = null,
    /** Receipt of an asynchronous (202) claim — kept so reconciliation can poll the status lane. */
    val receipt: String? = null,
    /** True when the server shed this attempt pre-origin with `queue:"busy"` (retryable). */
    val queueBusy: Boolean? = null,
    /** Cloudflare request id of a summarized HTML error page (for faucet support). */
    val rayId: String? = null,
)

/** Persisted per-wallet faucet claim state (cached on the wallet row). */
@Serializable
data class FaucetClaimState(
    val lastOutcomeKind: String,
    val lastClaimAtEpochMs: Long,
    val nextEligibleAtEpochMs: Long? = null,
    val lifetimeGrantedFlop: Long = 0,
    val claimCount: Int = 0,
    /** True when the wallet's previous grant appears spent on inference (refill pool). */
    val refillEligible: Boolean? = null,
)

/** One persisted claim attempt (full audit trail, powers history + reconciliation). */
@Serializable
data class ClaimRecord(
    val id: Long,
    val accountId: String,
    val address: String,
    val nonce: String,
    val signatureHex: String,
    val requestedAtEpochMs: Long,
    val kind: ClaimOutcomeKind,
    val amountFlop: Long? = null,
    val txHash: String? = null,
    val transferStatus: String? = null,
    val reason: String? = null,
    val action: String? = null,
    val message: String? = null,
    val retryAfterSeconds: Long? = null,
    val nextEligibleAtEpochMs: Long? = null,
    val nextFreeAtEpochMs: Long? = null,
    val rewardGuidance: String? = null,
    val inferenceSpendUrl: String? = null,
    val reconciled: Boolean = false,
    /** Receipt of an asynchronous claim; reconciliation polls the status lane with it. */
    val receipt: String? = null,
)

/** Local, honest eligibility estimate for one wallet (never a reward promise). */
@Serializable
data class ClaimEligibility(
    val eligible: Boolean,
    val reason: String,
    val nextEligibleAtEpochMs: Long? = null,
    /** "starter" (first grant) or "refill" (previous grant spent on inference). */
    val expectedKind: String,
    /** Granted claims on this IP within the rolling 24 h window (local estimate; null when unknown). */
    val ipGrantsUsedToday: Int? = null,
    /** Server-advertised per-IP grant budget per rolling day (null when unknown). */
    val ipGrantsPerDay: Int? = null,
    /** Remaining FLOP in the pool the next claim would draw from (null when unknown). */
    val poolRemainingFlop: Long? = null,
)

/** Aggregate network stats (flopmesh live + gpus snapshot). */
@Serializable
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

/** One ready miner from the public leaderboard. */
@Serializable
data class MinerInfo(
    val name: String,
    val operator: String,
    val address: String,
    val model: String,
    val ready: Boolean,
    val inProgress: Int,
    val latencyMs: Long,
    val minEscrowFlop: String,
)

/** Ed25519 did:key identity (technocore signed lane). */
@Serializable
data class DidKey(
    val did: String,
    val secretHex: String,
)

// ---------------------------------------------------------------------------
// Wallet
// ---------------------------------------------------------------------------

/** A wallet stored on-device; the seed phrase lives encrypted in the vault. */
@Serializable
data class WalletAccount(
    val id: String,
    val name: String,
    val address: String,
    val publicKeyHex: String,
    val createdAt: Long,
    val balance: AccountBalance? = null,
    val orderIndex: Int = 0,
    val mnemonicWordCount: Int = 12,
    val claimState: FaucetClaimState? = null,
)

// ---------------------------------------------------------------------------
// Airdrop tasks
// ---------------------------------------------------------------------------

enum class TaskCategory { Setup, Daily, Advanced, Safety }

enum class TaskDifficulty { Easy, Medium, Hard }

@Serializable
data class TaskLink(
    val label: String,
    val url: String,
)

@Serializable
data class AirdropTask(
    val id: String,
    val category: TaskCategory,
    val title: String,
    val description: String,
    val detail: String? = null,
    val links: List<TaskLink> = emptyList(),
    val difficulty: TaskDifficulty = TaskDifficulty.Easy,
)

@Serializable
data class TaskState(
    val taskId: String,
    val done: Boolean,
    val doneAtEpochMs: Long? = null,
)

// ---------------------------------------------------------------------------
// Guide (bundled content, docs/content/guide.json)
// ---------------------------------------------------------------------------

@Serializable
data class GuideStep(
    val title: String,
    val body: String,
    val links: List<TaskLink> = emptyList(),
)

@Serializable
data class GuideSection(
    val id: String,
    val title: String,
    val intro: String,
    val steps: List<GuideStep>,
    val links: List<TaskLink> = emptyList(),
)

@Serializable
data class GuideContent(
    val updatedAt: String,
    val sections: List<GuideSection>,
)

// ---------------------------------------------------------------------------
// AI providers & chat
// ---------------------------------------------------------------------------

@Serializable
enum class AiProviderType { OpenRouter, NvidiaNim, Custom }

@Serializable
data class AiProviderConfig(
    val id: String,
    val type: AiProviderType,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val temperature: Double = 0.4,
    val maxTokens: Long = 2048,
) {
    val displayBaseUrl: String get() =
        if (type == AiProviderType.OpenRouter) {
            "openrouter.ai/api/v1"
        } else if (type == AiProviderType.NvidiaNim) {
            "integrate.api.nvidia.com/v1"
        } else {
            baseUrl
        }
}

@Serializable
enum class AiRole { User, Assistant, System }

@Serializable
data class AiMessage(
    val role: AiRole,
    val content: String,
)

@Serializable
data class AiChatResult(
    val content: String,
    val model: String,
    val promptTokens: Long,
    val completionTokens: Long,
)

@Serializable
data class ChatSession(
    val id: String,
    val title: String,
    val createdAt: Long,
    val messages: List<AiMessage> = emptyList(),
)

/** Campaign phases: the testnet opening is officially UNSCORED right now. */
@Serializable
enum class CampaignPhase { Unscored, Scored, Completed }

@Serializable
enum class CampaignStatus { Active, Upcoming, Completed }

@Serializable
enum class ThemeMode { System, Dark, Light }

@Serializable
enum class AnnouncementSource { DOCS, RELEASES, FAUCET }

/** One tracked campaign (content bundled from official docs only). */
@Serializable
data class Campaign(
    val id: String,
    val title: String,
    val status: CampaignStatus,
    val phase: CampaignPhase,
    val summary: String,
    val detail: String? = null,
    val sourceUrl: String,
    val sourceLabel: String,
    val checklistTaskIds: List<String> = emptyList(),
    val rewardSummary: String? = null,
    val keyDates: List<TaskLink> = emptyList(),
    /** True when a date/figure is a community estimate, not an official fact. */
    val estimate: Boolean = false,
)

/** A detected ecosystem announcement (docs change / release / faucet event). */
@Serializable
data class Announcement(
    val id: String,
    val source: AnnouncementSource,
    val title: String,
    val summary: String,
    val url: String? = null,
    val publishedAtEpochMs: Long,
    val seen: Boolean = false,
)

// ---------------------------------------------------------------------------
// App settings
// ---------------------------------------------------------------------------

@Serializable
data class NotificationPrefs(
    val dailyReminderEnabled: Boolean = true,
    val reminderHour: Int = 9,
    val reminderMinute: Int = 0,
    val faucetReminderEnabled: Boolean = true,
    val snapshotAlertsEnabled: Boolean = true,
    /** AI opportunity alerts: a background agent suggests the next best action. */
    val aiAlertsEnabled: Boolean = false,
    /** Faucet-ready alerts: fires when the active wallet can claim again. */
    val faucetReadyAlerts: Boolean = true,
    /** New-announcement alerts (docs changes, releases, faucet pool events). */
    val announcementAlerts: Boolean = true,
    /** Opt-in auto-claim: the app claims for the active wallet when eligible
     * (respects per-IP caps and quiet hours; never touches captcha pools). */
    val autoClaimEnabled: Boolean = false,
    /** Quiet hours: no notifications inside the window (nothing is lost — jobs still run). */
    val quietHoursEnabled: Boolean = false,
    /** Quiet window start hour, 0..23 (inclusive). */
    val quietStartHour: Int = 22,
    /** Quiet window end hour, 0..23 (exclusive). */
    val quietEndHour: Int = 8,
    /** Reminder cadence in hours for periodic reminders (faucet, balance). 6/12/24/48. */
    val reminderFrequencyHours: Int = 24,
)

@Serializable
data class AppSettings(
    val firstRunDone: Boolean = false,
    val appLockEnabled: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.System,
    val notifications: NotificationPrefs = NotificationPrefs(),
    val activeAiConfigId: String? = null,
    /**
     * Optional custom Substrate JSON-RPC endpoint (must speak the same
     * FLOP Testnet chain). Null/blank = the verified default endpoint.
     */
    val customRpcUrl: String? = null,
)
