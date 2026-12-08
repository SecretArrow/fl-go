package com.secretarrow.flgo.core.data.repo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.crypto.CryptoVault
import com.secretarrow.flgo.core.data.db.ActivityEventDao
import com.secretarrow.flgo.core.data.db.ActivityEventEntity
import com.secretarrow.flgo.core.data.model.DidKey
import com.secretarrow.flgo.core.data.model.WalletAccount
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * DataStore-backed [WalletRepository]. Storage layout:
 * - account list: one JSON array under [KEY_ACCOUNTS] (balance cached inline);
 * - active account id: [KEY_ACTIVE_ID], falling back to the first account;
 * - seed phrases: per-account Base64 blobs under "seed_<id>", encrypted at rest
 *   with the Android Keystore via [CryptoVault] — never plain text;
 * - per-account DID keys: encrypted blobs under "did_<id>", created lazily via
 *   the core's Ed25519 did:key module (each wallet owns its own identity).
 *
 * No Android UI dependencies: DataStore, vault, bridge and the activity DAO
 * are injectable so the class is fully unit-testable with fakes.
 */
@Singleton
class WalletRepositoryImpl
    @Inject
    constructor(
        private val bridge: FlCoreBridge,
        private val vault: CryptoVault,
        private val dataStore: DataStore<Preferences>,
        private val activityDao: ActivityEventDao,
    ) : WalletRepository {
        override val accounts: Flow<List<WalletAccount>> =
            dataStore.data
                .map { prefs -> decodeAccounts(prefs[KEY_ACCOUNTS]) }

        override val activeAccount: Flow<WalletAccount?> =
            dataStore.data
                .map { prefs ->
                    val list = decodeAccounts(prefs[KEY_ACCOUNTS])
                    val activeId = prefs[KEY_ACTIVE_ID]
                    list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
                }

        override suspend fun createWallet(
            name: String,
            words: Int,
        ): WalletAccount {
            val mnemonic = bridge.generateMnemonic(words)
            val address = bridge.importWallet(mnemonic)
            val account = storeAccount(name, mnemonic, address)
            activityDao.insert(
                ActivityEventEntity(
                    accountId = account.id,
                    address = account.address,
                    kind = ActivityKinds.WALLET_CREATED,
                    detail = "Wallet created in the app",
                    freeFlop = null,
                    nonce = null,
                    occurredAt = System.currentTimeMillis(),
                ),
            )
            return account
        }

        /**
         * Temporary DataStore-backed batch create (wave-0 shim). The Room-backed
         * rework (ARCHITECTURE_DELTA module C) replaces this with chunked
         * transactions; until then this reuses [createWallet] without stealing
         * the active wallet, enforcing [WalletRepository.MAX_WALLETS].
         */
        override suspend fun createWallets(
            count: Int,
            words: Int,
            namePrefix: String,
        ): List<WalletAccount> {
            require(count >= 1) { "count must be at least 1" }
            val previousActive = dataStore.data.first()[KEY_ACTIVE_ID]
            val created = mutableListOf<WalletAccount>()
            try {
                repeat(count) {
                    val existing = decodeAccounts(dataStore.data.first()[KEY_ACCOUNTS]).size
                    check(existing < WalletRepository.MAX_WALLETS) { "Wallet limit reached (${WalletRepository.MAX_WALLETS})" }
                    val name = if (namePrefix.isBlank()) "Account ${existing + 1}" else "$namePrefix ${existing + 1}"
                    created += createWallet(name, words)
                }
            } finally {
                previousActive?.let { setActive(it) }
            }
            return created
        }

        override suspend fun importWallet(
            name: String,
            mnemonic: String,
        ): WalletAccount {
            if (!bridge.verifyMnemonic(mnemonic)) throw FlCoreException("Invalid recovery phrase")
            val address = bridge.importWallet(mnemonic)
            val account = storeAccount(name, mnemonic, address)
            activityDao.insert(
                ActivityEventEntity(
                    accountId = account.id,
                    address = account.address,
                    kind = ActivityKinds.WALLET_IMPORTED,
                    detail = "Recovery phrase imported",
                    freeFlop = null,
                    nonce = null,
                    occurredAt = System.currentTimeMillis(),
                ),
            )
            return account
        }

        override suspend fun setActive(id: String) {
            dataStore.edit { prefs -> prefs[KEY_ACTIVE_ID] = id }
        }

        override suspend fun rename(
            id: String,
            name: String,
        ) {
            dataStore.edit { prefs ->
                val list = decodeAccounts(prefs[KEY_ACCOUNTS])
                prefs[KEY_ACCOUNTS] =
                    json.encodeToString(
                        list.map {
                            if (it.id == id) {
                                it.copy(name = name.trim().ifBlank { it.name })
                            } else {
                                it
                            }
                        },
                    )
            }
        }

        override suspend fun walletCount(): Int = decodeAccounts(dataStore.data.first()[KEY_ACCOUNTS]).size

        override suspend fun delete(id: String) {
            dataStore.edit { prefs ->
                prefs[KEY_ACCOUNTS] =
                    json.encodeToString(
                        decodeAccounts(prefs[KEY_ACCOUNTS]).filterNot { it.id == id },
                    )
                prefs.remove(seedKey(id))
                prefs.remove(didKey(id))
                if (prefs[KEY_ACTIVE_ID] == id) prefs.remove(KEY_ACTIVE_ID)
            }
            activityDao.clearForAccount(id)
        }

        override suspend fun revealMnemonic(id: String): String {
            val blob =
                dataStore.data.first()[seedKey(id)]
                    ?: throw FlCoreException("No recovery phrase stored for this account")
            return String(vault.decrypt(Base64.getDecoder().decode(blob)), Charsets.UTF_8)
        }

        override suspend fun refreshBalance(id: String): WalletAccount {
            val current = getAccount(id) ?: throw FlCoreException("Account not found")
            val balance = bridge.balance(current.address)
            dataStore.edit { prefs ->
                prefs[KEY_ACCOUNTS] =
                    json.encodeToString(
                        decodeAccounts(prefs[KEY_ACCOUNTS]).map { if (it.id == id) it.copy(balance = balance) else it },
                    )
            }
            recordBalanceActivity(id, current, balance)
            return current.copy(balance = balance)
        }

        override suspend fun getAccount(id: String): WalletAccount? =
            dataStore.data
                .first()[KEY_ACCOUNTS]
                ?.let { decodeAccounts(it) }
                ?.firstOrNull { it.id == id }

        override suspend fun did(id: String): DidKey {
            dataStore.data.first()[didKey(id)]?.let { blob ->
                runCatching {
                    json.decodeFromString<DidKey>(
                        String(vault.decrypt(Base64.getDecoder().decode(blob)), Charsets.UTF_8),
                    )
                }.getOrNull()?.let { return it }
            }
            val key = bridge.createDid()
            dataStore.edit { prefs ->
                prefs[didKey(id)] =
                    Base64
                        .getEncoder()
                        .encodeToString(vault.encrypt(json.encodeToString(key).toByteArray(Charsets.UTF_8)))
            }
            return key
        }

        override suspend fun didSign(
            id: String,
            message: String,
        ): String = bridge.didSign(did(id).secretHex, message)

        override suspend fun technocoreSayUrl(
            id: String,
            room: String,
            nick: String,
            text: String,
        ): String = bridge.technocoreSignedUrl(did(id).secretHex, room, nick, text)

        /**
         * Records balance / nonce changes into the Room activity log so the
         * participation statistics and the activity panel work offline. The
         * baseline is the balance cached before this refresh, so the first
         * observed change is logged too.
         */
        private suspend fun recordBalanceActivity(
            id: String,
            previous: WalletAccount,
            balance: com.secretarrow.flgo.core.data.model.AccountBalance,
        ) {
            // The first observed balance (baseline == null) establishes the
            // baseline silently; only *changes* afterwards are logged.
            val baseline = previous.balance ?: return
            val freeChanged = baseline.freeFlop != balance.freeFlop
            val nonceChanged = baseline.nonce != balance.nonce
            if (!freeChanged && !nonceChanged) return
            val detail =
                buildString {
                    if (freeChanged) append("Balance changed: ${baseline.freeFlop} → ${balance.freeFlop} FLOP. ")
                    if (nonceChanged) append("Nonce changed: ${baseline.nonce} → ${balance.nonce} (new on-chain activity).")
                }.trim()
            activityDao.insert(
                ActivityEventEntity(
                    accountId = id,
                    address = balance.address,
                    kind =
                        if (nonceChanged) {
                            ActivityKinds.NONCE_CHANGED
                        } else {
                            ActivityKinds.BALANCE_CHANGED
                        },
                    detail = detail,
                    freeFlop = balance.freeFlop,
                    nonce = balance.nonce,
                    occurredAt = System.currentTimeMillis(),
                ),
            )
        }

        /**
         * Persists a new account plus its encrypted seed. The account list JSON and
         * the encrypted blob are written in one atomic [edit] so they can never drift
         * apart. The new account becomes the active one (standard wallet UX).
         */
        private suspend fun storeAccount(
            name: String,
            mnemonic: String,
            address: String,
        ): WalletAccount {
            val encrypted = Base64.getEncoder().encodeToString(vault.encrypt(mnemonic.toByteArray(Charsets.UTF_8)))
            // The pure-Kotlin core derives the sr25519 public key locally, so the
            // account record stores the real key (the Rust version reserved it).
            val publicKeyHex =
                runCatching {
                    com.secretarrow.flgo.core.crypto.WalletKeys
                        .importWallet(mnemonic)
                        .publicKeyHex
                }.getOrDefault("")
            var created: WalletAccount? = null
            dataStore.edit { prefs ->
                val existing = decodeAccounts(prefs[KEY_ACCOUNTS])
                if (existing.any { it.address == address }) throw FlCoreException("This wallet is already on this device")
                val account =
                    WalletAccount(
                        id = UUID.randomUUID().toString(),
                        name = name.trim().ifBlank { "Account ${existing.size + 1}" },
                        address = address,
                        publicKeyHex = publicKeyHex,
                        createdAt = System.currentTimeMillis(),
                    )
                prefs[KEY_ACCOUNTS] = json.encodeToString(existing + account)
                prefs[seedKey(account.id)] = encrypted
                prefs[KEY_ACTIVE_ID] = account.id
                created = account
            }
            return created ?: throw FlCoreException("Wallet could not be stored")
        }

        private fun decodeAccounts(raw: String?): List<WalletAccount> = raw?.let { runCatching { json.decodeFromString<List<WalletAccount>>(it) }.getOrNull() } ?: emptyList()

        companion object {
            private val KEY_ACCOUNTS = stringPreferencesKey("wallet_accounts")
            private val KEY_ACTIVE_ID = stringPreferencesKey("wallet_active_id")
            private val json = Json { ignoreUnknownKeys = true }

            private fun seedKey(id: String) = stringPreferencesKey("seed_$id")

            private fun didKey(id: String) = stringPreferencesKey("did_$id")
        }
    }
