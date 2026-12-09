package com.secretarrow.flgo.core

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.secretarrow.flgo.BuildConfig
import com.secretarrow.flgo.core.ai.AiClient
import com.secretarrow.flgo.core.chain.FaucetClient
import com.secretarrow.flgo.core.chain.FaucetClientV2
import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.chain.StatsClient
import com.secretarrow.flgo.core.chain.SubstrateRpc
import com.secretarrow.flgo.core.crypto.DidKey as DidCrypto
import com.secretarrow.flgo.core.crypto.Sr25519Signing
import com.secretarrow.flgo.core.crypto.WalletKeys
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
import com.secretarrow.flgo.core.net.FlHttp
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/** DataStore key for the optional custom Substrate RPC endpoint (Settings → Network). */
object RpcKeys {
    val CUSTOM_RPC_URL = stringPreferencesKey("custom_rpc_url")
}

/**
 * Pure-Kotlin implementation of [FlCoreBridge] — no Rust, no JNI. All wallet
 * cryptography (BIP39, sr25519, SS58), the Substrate JSON-RPC client, the
 * faucet client, the network stats client, the AI provider client and the
 * DID module are implemented in Kotlin and validated against the same test
 * vectors as the Rust core they replace.
 */
@Singleton
class KotlinFlCore
    @Inject
    constructor(
        private val dataStore: DataStore<Preferences>,
    ) : FlCoreBridge {
        private val http = FlHttp()
        private val faucet = FaucetClient(http)
        private val faucetV2 = FaucetClientV2(http)
        private val stats = StatsClient(http)
        private val ai = AiClient(http)

        /**
         * Claim route advertised by the latest /limits snapshot (see
         * [faucetStatusV2]); null until then — claims fall back to the
         * official [FaucetClientV2.AGENT_CLAIM_PATH] constant.
         */
        private var advertisedClaimPath: String? = null

        /**
         * The RPC endpoint for one call: the user-configured custom URL when set
         * (Settings → Network), else the verified default endpoint.
         */
        private suspend fun rpc(): SubstrateRpc {
            val custom =
                runCatching { dataStore.data.first()[RpcKeys.CUSTOM_RPC_URL] }
                    .getOrNull()
                    ?.trim()
                    .orEmpty()
            return SubstrateRpc(http, custom.ifBlank { FlConstants.FLOP_RPC })
        }

        override suspend fun version(): CoreVersion =
            withContext(Dispatchers.IO) {
                CoreVersion(
                    version = BuildConfig.VERSION_NAME,
                    network = FlConstants.NETWORK,
                    chain = FlConstants.CHAIN_NAME,
                    ss58Format = FlConstants.FLOP_SS58_FORMAT,
                    tokenSymbol = FlConstants.TOKEN_SYMBOL,
                    tokenDecimals = FlConstants.FLOP_DECIMALS,
                )
            }

        override suspend fun generateMnemonic(words: Int): String =
            withContext(Dispatchers.IO) {
                WalletKeys.generateMnemonic(words)
            }

        override suspend fun verifyMnemonic(mnemonic: String): Boolean =
            withContext(Dispatchers.IO) {
                WalletKeys.verifyMnemonic(mnemonic)
            }

        override suspend fun importWallet(mnemonic: String): String =
            withContext(Dispatchers.IO) {
                WalletKeys.importWallet(mnemonic).address
            }

        override suspend fun balance(address: String): AccountBalance =
            withContext(Dispatchers.IO) {
                val info = rpc().getBalance(address)
                AccountBalance(
                    address = info.address,
                    freeFlop = info.freeFlop,
                    reservedFlop = info.reservedFlop,
                    nonce = info.nonce,
                )
            }

        override suspend fun faucetStatus(): FaucetStatus =
            withContext(Dispatchers.IO) {
                val s = faucet.status()
                FaucetStatus(
                    status = s.status,
                    balanceFlop = s.balanceFlop,
                    dailyCapUsedFlop = s.dailyCapUsedFlop,
                    dailyCapLimitFlop = s.dailyCapLimitFlop,
                    dailyCapRemainingFlop = s.dailyCapRemainingFlop,
                    grantFlop = s.grantFlop,
                    refillFlop = s.refillFlop,
                    rolling24hCapFlop = s.rolling24hCapFlop,
                    minimumRefillSpendFlop = s.minimumRefillSpendFlop,
                    chatStarterAvailable = s.chatStarterAvailable,
                    chatStarterUrl = s.chatStarterUrl,
                    cooldownSeconds = s.cooldownSeconds,
                    faucetUrl = s.faucetUrl,
                )
            }

        override suspend fun faucetClaim(address: String): FaucetClaimResult =
            withContext(Dispatchers.IO) {
                val c = faucet.claim(address)
                FaucetClaimResult(
                    granted = c.granted,
                    amountFlop = c.amountFlop,
                    requiresWeb = c.requiresWeb,
                    url = c.url,
                    message = c.message,
                )
            }

        override suspend fun faucetChainInfo(): FaucetChainInfo =
            withContext(Dispatchers.IO) {
                try {
                    faucetV2.chainInfo()
                } catch (e: java.io.IOException) {
                    throw FlCoreException("network error: ${e.message ?: "chain query failed"}")
                } catch (e: SerializationException) {
                    throw FlCoreException("invalid /chain payload: ${e.message ?: "unparseable response"}")
                } catch (e: IllegalArgumentException) {
                    throw FlCoreException("invalid /chain payload: ${e.message ?: "unrecognized response shape"}")
                }
            }

        override suspend fun faucetStatusV2(): FaucetStatusSnapshot =
            withContext(Dispatchers.IO) {
                try {
                    val snapshot = faucetV2.status()
                    advertisedClaimPath = snapshot.claimPath
                    snapshot
                } catch (e: java.io.IOException) {
                    throw FlCoreException("network error: ${e.message ?: "limits query failed"}")
                } catch (e: SerializationException) {
                    throw FlCoreException("invalid /limits payload: ${e.message ?: "unparseable response"}")
                } catch (e: IllegalArgumentException) {
                    throw FlCoreException("invalid /limits payload: ${e.message ?: "unrecognized response shape"}")
                } catch (e: IllegalStateException) {
                    throw FlCoreException(e.message ?: "invalid /limits payload")
                }
            }

        override suspend fun faucetClaimSigned(
            address: String,
            nonce: String,
            signatureHex: String,
            asyncClaims: Boolean,
        ): FaucetClaimV2Result =
            withContext(Dispatchers.IO) {
                // POST to the server-advertised claim route when the last
                // /limits snapshot advertised one, else the official constant.
                faucetV2.claim(address, nonce, signatureHex, claimPath = advertisedClaimPath, asyncClaims = asyncClaims)
            }

        override suspend fun faucetClaimStatus(receipt: String): FaucetClaimV2Result =
            withContext(Dispatchers.IO) {
                faucetV2.claimStatus(receipt, claimPath = advertisedClaimPath)
            }

        override suspend fun sr25519SignMessage(
            mnemonic: String,
            message: String,
        ): String =
            withContext(Dispatchers.IO) {
                try {
                    Sr25519Signing.signMnemonic(mnemonic, message)
                } catch (e: IllegalArgumentException) {
                    throw FlCoreException(e.message ?: "invalid mnemonic")
                }
            }

        override suspend fun sr25519VerifySignature(
            signatureHex: String,
            message: String,
            publicKeyHex: String,
        ): Boolean =
            withContext(Dispatchers.IO) {
                Sr25519Signing.verify(signatureHex, message, publicKeyHex)
            }

        override suspend fun networkStats(): NetworkStats =
            withContext(Dispatchers.IO) {
                val s = stats.networkStats()
                NetworkStats(
                    headBlock = s.headBlock,
                    feeMultiplier = s.feeMultiplier,
                    readyMiners = s.readyMiners,
                    minEscrowFlop = s.minEscrowFlop,
                    recommendedDailyGrantFlop = s.recommendedDailyGrantFlop,
                    updatedAt = s.updatedAt,
                    gpusH100e = s.gpusH100e,
                    gpuProviders = s.gpuProviders,
                )
            }

        override suspend fun leaderboard(): List<MinerInfo> =
            withContext(Dispatchers.IO) {
                stats.leaderboard().map { m ->
                    MinerInfo(
                        name = m.name,
                        operator = m.operator,
                        address = m.miner,
                        model = m.model,
                        ready = m.ready,
                        inProgress = m.inProgress,
                        latencyMs = m.latencyMs,
                        minEscrowFlop = m.minEscrowFlop,
                    )
                }
            }

        override suspend fun aiChat(
            config: AiProviderConfig,
            messages: List<AiMessage>,
        ): AiChatResult =
            withContext(Dispatchers.IO) {
                try {
                    ai.chat(config, messages)
                } catch (e: IllegalStateException) {
                    throw FlCoreException(e.message ?: "chat request failed")
                } catch (e: IllegalArgumentException) {
                    throw FlCoreException(e.message ?: "invalid AI configuration")
                } catch (e: java.io.IOException) {
                    throw FlCoreException("network error: ${e.message ?: "request failed"}")
                }
            }

        override suspend fun aiModels(config: AiProviderConfig): List<String> =
            withContext(Dispatchers.IO) {
                try {
                    ai.models(config)
                } catch (e: IllegalStateException) {
                    throw FlCoreException(e.message ?: "models request failed")
                } catch (e: IllegalArgumentException) {
                    throw FlCoreException(e.message ?: "invalid AI configuration")
                } catch (e: java.io.IOException) {
                    throw FlCoreException("network error: ${e.message ?: "request failed"}")
                }
            }

        override suspend fun createDid(): DidKey =
            withContext(Dispatchers.IO) {
                val identity = DidCrypto.create()
                DidKey(identity.did, identity.secretHex)
            }

        override suspend fun didSign(
            secretHex: String,
            message: String,
        ): String =
            withContext(Dispatchers.IO) {
                try {
                    DidCrypto.sign(secretHex, message)
                } catch (e: IllegalArgumentException) {
                    throw FlCoreException(e.message ?: "invalid DID secret")
                }
            }

        override suspend fun technocoreSignedUrl(
            secretHex: String,
            room: String,
            nick: String,
            text: String,
        ): String =
            withContext(Dispatchers.IO) {
                try {
                    DidCrypto.technocoreSignedUrl(secretHex, room, nick, text)
                } catch (e: IllegalArgumentException) {
                    throw FlCoreException(e.message ?: "invalid DID secret")
                }
            }
    }
