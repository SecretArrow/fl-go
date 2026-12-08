package com.secretarrow.flgo.core.crypto

/**
 * sr25519 (schnorrkel) message signing and verification, polkadot.js-compatible
 * (SigningContext "substrate" — the context @polkadot/wasm-crypto uses, and the
 * one the FLOP faucet verifies against).
 *
 * NOTE (wave-0): this object is a deliberately-thin stub that keeps the build
 * green. The real implementation (Keccak-f1600 → STROBE-128 → Merlin transcript
 * → schnorrkel sign/verify, all in pure Kotlin) replaces this file — see
 * research/ARCHITECTURE_DELTA.md, module A. Every function below must end up
 * byte-exact against the polkadot.js vectors in research/faucet/claim-vectors.json.
 */
object Sr25519Signing {
    /** Signs [message] with the sr25519 key derived from [mnemonic]; 0x-hex 64 bytes. */
    fun signMnemonic(
        mnemonic: String,
        message: String,
    ): String = notImplemented()

    /** Signs [message] with a raw 32-byte mini secret (hex, optional 0x). */
    fun signSeed(
        miniSecretHex: String,
        message: String,
    ): String = notImplemented()

    /** Verifies a 0x-hex sr25519 signature against the given 0x-hex public key. */
    fun verify(
        signatureHex: String,
        message: String,
        publicKeyHex: String,
    ): Boolean = notImplemented()

    private fun notImplemented(): Nothing = throw NotImplementedError("sr25519 signing lands with the crypto module (ARCHITECTURE_DELTA.md module A)")
}
