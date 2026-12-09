package com.secretarrow.flgo.core

import com.secretarrow.flgo.core.data.model.AccountBalance
import com.secretarrow.flgo.core.data.model.AiChatResult
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.CoreVersion
import com.secretarrow.flgo.core.data.model.DidKey
import com.secretarrow.flgo.core.data.model.FaucetChainInfo
import com.secretarrow.flgo.core.data.model.FaucetClaimResult
import com.secretarrow.flgo.core.data.model.FaucetClaimV2Result
import com.secretarrow.flgo.core.data.model.FaucetStatus
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.MinerInfo
import com.secretarrow.flgo.core.data.model.NetworkStats

/**
 * Provider-agnostic gateway to the pure-Kotlin core. Production uses
 * [KotlinFlCore]; tests and previews inject fakes. All functions run on the
 * IO dispatcher and translate failures into typed exceptions.
 */
interface FlCoreBridge {
    suspend fun version(): CoreVersion

    suspend fun generateMnemonic(words: Int = 12): String

    suspend fun verifyMnemonic(mnemonic: String): Boolean

    suspend fun importWallet(mnemonic: String): String // returns SS58 address; throws on invalid

    suspend fun balance(address: String): AccountBalance

    suspend fun faucetStatus(): FaucetStatus

    suspend fun faucetClaim(address: String): FaucetClaimResult

    /** GET /chain — faucet identity, verified before any signed claim. */
    suspend fun faucetChainInfo(): FaucetChainInfo

    /** GET /limits — full pools / caps / cooldown snapshot. */
    suspend fun faucetStatusV2(): FaucetStatusSnapshot

    /**
     * POST /v1/testnet/agent-claims with a wallet-signed claim (typed outcome).
     * [asyncClaims] mirrors the /chain flag: when true the POST carries
     * `async: true` and 202 pending receipts are followed on the status lane.
     */
    suspend fun faucetClaimSigned(
        address: String,
        nonce: String,
        signatureHex: String,
        asyncClaims: Boolean = false,
    ): FaucetClaimV2Result

    /**
     * GET {claimPath}/status with a held claim receipt — settles an
     * asynchronous `grant_pending` record without re-POSTing anything.
     */
    suspend fun faucetClaimStatus(receipt: String): FaucetClaimV2Result

    /** sr25519-signs [message] with the wallet key derived from [mnemonic] (0x-hex). */
    suspend fun sr25519SignMessage(
        mnemonic: String,
        message: String,
    ): String

    /** Verifies an sr25519 0x-hex signature against a 0x-hex public key. */
    suspend fun sr25519VerifySignature(
        signatureHex: String,
        message: String,
        publicKeyHex: String,
    ): Boolean

    suspend fun networkStats(): NetworkStats

    suspend fun leaderboard(): List<MinerInfo>

    suspend fun aiChat(
        config: AiProviderConfig,
        messages: List<AiMessage>,
    ): AiChatResult

    suspend fun aiModels(config: AiProviderConfig): List<String>

    suspend fun createDid(): DidKey

    suspend fun didSign(
        secretHex: String,
        message: String,
    ): String

    suspend fun technocoreSignedUrl(
        secretHex: String,
        room: String,
        nick: String,
        text: String,
    ): String
}

/** Uniform failure from the core. */
class FlCoreException(
    message: String,
) : Exception(message)
