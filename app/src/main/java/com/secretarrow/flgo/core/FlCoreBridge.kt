package com.secretarrow.flgo.core

import com.secretarrow.flgo.core.data.model.AccountBalance
import com.secretarrow.flgo.core.data.model.AiChatResult
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.CoreVersion
import com.secretarrow.flgo.core.data.model.DidKey
import com.secretarrow.flgo.core.data.model.FaucetClaimResult
import com.secretarrow.flgo.core.data.model.FaucetStatus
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
