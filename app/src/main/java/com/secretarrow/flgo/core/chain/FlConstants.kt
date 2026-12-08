package com.secretarrow.flgo.core.chain

/**
 * Verified FLOP Network endpoints and chain constants (validated live
 * 2026-12-07; see README and the docs/ knowledge base).
 */
object FlConstants {
    /** Latest stable Chrome UA (reduced format, Android). */
    const val UA_CHROME_ANDROID: String =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Mobile Safari/537.36"

    /** Token decimals of the FLOP chain (from system_properties). */
    const val FLOP_DECIMALS: Int = 18

    /** SS58 prefix of the FLOP testnet (42). */
    const val FLOP_SS58_FORMAT: Int = 42

    /** Signed D10 Testnet genesis — binds faucet /chain identity and claim messages. */
    const val D10_GENESIS_HASH: String = "0x918abd58fb16306b30ef3886514cfaebffecb4de43e82b6f8ec4795c43cfd800"

    /** Public RPC endpoint (HTTP; WebSocket also exists at wss://testnet.flop.network/). */
    const val FLOP_RPC: String = "https://testnet.flop.network/"

    /** Faucet base URL. */
    const val FAUCET_URL: String = "https://faucet.flop.network"

    /** Community indexer endpoints (flopmesh) + GPU market snapshot. */
    const val MINERS_URL: String = "https://flopmesh.com/api/miners?all=1"
    const val FALLBACK_MINERS_URL: String = "https://euinfer.stream/api/miners"
    const val LIVE_URL: String = "https://flopmesh.com/live"
    const val GPUS_SNAPSHOT_URL: String = "https://gpus.flop.finance/api/snapshot.csv"

    /** OpenAI-compatible provider presets used by the AI client. */
    const val AI_OPENROUTER_BASE: String = "https://openrouter.ai/api/v1"
    const val AI_NIM_BASE: String = "https://integrate.api.nvidia.com/v1"

    /** Chain identity defaults (system_chain / system_properties fallbacks). */
    const val CHAIN_NAME: String = "FLOP Testnet"
    const val TOKEN_SYMBOL: String = "FLOP"
    const val NETWORK: String = "flop_testnet"
}
