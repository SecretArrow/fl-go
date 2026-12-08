package com.secretarrow.flgo.core.data.repo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.crypto.CryptoVault
import com.secretarrow.flgo.testing.FakeActivityEventDao
import com.secretarrow.flgo.testing.FakeCryptoVault
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.TEST_MNEMONIC_12
import com.secretarrow.flgo.testing.newTestDataStore
import com.secretarrow.flgo.testing.testBalance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WalletRepositoryImplTest {
    private lateinit var bridge: FakeFlCoreBridge
    private lateinit var vault: CryptoVault
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var activityDao: FakeActivityEventDao
    private lateinit var repo: WalletRepositoryImpl

    @Before
    fun setUp() {
        bridge = FakeFlCoreBridge()
        vault = FakeCryptoVault()
        dataStore = newTestDataStore("wallet")
        activityDao = FakeActivityEventDao()
        repo = WalletRepositoryImpl(bridge, vault, dataStore, activityDao)
    }

    @Test
    fun `createWallet generates a phrase, imports the address and activates the account`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            assertEquals(listOf(12), bridge.generateMnemonicCalls)
            assertEquals(listOf(TEST_MNEMONIC_12), bridge.importWalletCalls)
            assertEquals("Main", account.name)
            assertEquals(bridge.importWalletAddress, account.address)
            assertEquals(account, repo.activeAccount.first())
            assertEquals(1, repo.accounts.first().size)
        }

    @Test
    fun `createWallet defaults the name to the next account number`() =
        runTest {
            val account = repo.createWallet("  ", 12)

            assertEquals("Account 1", account.name)
        }

    @Test
    fun `the seed phrase is stored encrypted and revealMnemonic round-trips it`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            val rawPrefs = dataStore.data.first().asMap()
            val seedEntry = rawPrefs.entries.first { it.key.name.startsWith("seed_") }
            val storedSeed = seedEntry.value as String

            assertFalse("seed must not be stored in plain text", storedSeed.contains(TEST_MNEMONIC_12))
            assertEquals(TEST_MNEMONIC_12, repo.revealMnemonic(account.id))
        }

    @Test
    fun `createWallet rejects a duplicate address`() =
        runTest {
            repo.createWallet("First", 12)

            try {
                repo.createWallet("Second", 12)
                error("expected FlCoreException")
            } catch (expected: FlCoreException) {
                assertEquals("This wallet is already on this device", expected.message)
            }
            assertEquals(1, repo.accounts.first().size)
        }

    @Test
    fun `importWallet verifies the phrase first and stores the account`() =
        runTest {
            val account = repo.importWallet("Imported", TEST_MNEMONIC_12)

            assertEquals(listOf(TEST_MNEMONIC_12), bridge.verifyMnemonicCalls)
            assertEquals("Imported", account.name)
            assertEquals(TEST_MNEMONIC_12, repo.revealMnemonic(account.id))
        }

    @Test
    fun `importWallet rejects an invalid recovery phrase`() =
        runTest {
            bridge.verifyMnemonicResult = false

            try {
                repo.importWallet("Bad", "not a valid phrase")
                error("expected FlCoreException")
            } catch (expected: FlCoreException) {
                assertEquals("Invalid recovery phrase", expected.message)
            }
            assertTrue(repo.accounts.first().isEmpty())
        }

    @Test
    fun `setActive switches the active account and delete falls back to the first`() =
        runTest {
            val first = repo.createWallet("First", 12)
            bridge.importWalletAddress = "5GrwmaOTHERaddress12345"
            val second = repo.createWallet("Second", 12)
            assertEquals(second.id, repo.activeAccount.first()?.id)

            repo.setActive(first.id)
            assertEquals(first.id, repo.activeAccount.first()?.id)

            repo.delete(first.id)
            // Fallback: active id removed, first remaining account becomes active.
            assertEquals(second.id, repo.activeAccount.first()?.id)
            assertEquals(listOf(second.id), repo.accounts.first().map { it.id })
        }

    @Test
    fun `delete removes the encrypted seed as well`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            val rawKeys =
                dataStore.data
                    .first()
                    .asMap()
                    .keys
            assertTrue(rawKeys.any { it.name == "seed_${account.id}" })

            repo.delete(account.id)

            assertTrue(
                dataStore.data
                    .first()
                    .asMap()
                    .keys
                    .none { it.name == "seed_${account.id}" },
            )
            assertNull(repo.getAccount(account.id))
        }

    @Test
    fun `refreshBalance caches the fresh balance on the account`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            bridge.balanceResult = testBalance(address = account.address, freeFlop = "42.5", nonce = 9)

            val refreshed = repo.refreshBalance(account.id)

            assertEquals("42.5", refreshed.balance?.freeFlop)
            assertEquals(9L, refreshed.balance?.nonce)
            assertEquals("42.5", repo.getAccount(account.id)?.balance?.freeFlop)
            assertEquals(listOf(account.address), bridge.balanceCalls)
        }

    @Test
    fun `refreshBalance fails for an unknown account`() =
        runTest {
            try {
                repo.refreshBalance("does-not-exist")
                error("expected FlCoreException")
            } catch (expected: FlCoreException) {
                assertEquals("Account not found", expected.message)
            }
        }

    @Test
    fun `did is created lazily once per account and stored encrypted`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            val first = repo.did(account.id)
            val second = repo.did(account.id)

            assertEquals(first, second)
            assertEquals(1, bridge.createDidCalls)
            // The persisted identity must not contain the plain-text did document.
            val stored =
                dataStore.data
                    .first()
                    .asMap()
                    .entries
                    .first { it.key.name == "did_${account.id}" }
                    .value as String
            assertFalse(stored.contains("did:key"))
        }

    @Test
    fun `each account owns its own DID identity`() =
        runTest {
            val a = repo.createWallet("A", 12)
            bridge.importWalletAddress = "5GrwmaFNkTzQ2AbCdEfGhX"
            val b = repo.importWallet("B", com.secretarrow.flgo.testing.TEST_MNEMONIC_12)

            repo.did(a.id)
            repo.did(b.id)
            assertEquals(2, bridge.createDidCalls)
            assertEquals(
                1,
                dataStore.data
                    .first()
                    .asMap()
                    .count { it.key.name == "did_${a.id}" },
            )
            assertEquals(
                1,
                dataStore.data
                    .first()
                    .asMap()
                    .count { it.key.name == "did_${b.id}" },
            )
        }

    @Test
    fun `didSign and technocoreSayUrl delegate to the bridge with the account DID`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            val signature = repo.didSign(account.id, "gm FLOP")
            val url = repo.technocoreSayUrl(account.id, room = "flop", nick = "anon", text = "gm FLOP")

            assertEquals("test-signature", signature)
            assertTrue(url.contains("technocore.chat/r/flop"))
        }

    @Test
    fun `delete removes the seed and DID blobs plus the activity log`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            repo.did(account.id)
            repo.didSign(account.id, "gm")

            repo.delete(account.id)
            val keys =
                dataStore.data
                    .first()
                    .asMap()
                    .keys
                    .map { it.name }
            assertFalse(keys.any { it.startsWith("seed_") || it.startsWith("did_") })
            assertTrue(activityDao.observeRecent().first().isEmpty())
        }

    @Test
    fun `refreshBalance records nonce and balance changes in the activity log`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            // The wallet-created lifecycle event is already logged; balance/nonce
            // tracking must stay silent while nothing changed.
            suspend fun balanceEvents() =
                activityDao.observeRecent().first().filter {
                    it.kind in setOf(ActivityKinds.BALANCE_CHANGED, ActivityKinds.NONCE_CHANGED)
                }

            // First refresh: no baseline yet → no balance event.
            repo.refreshBalance(account.id)
            assertTrue(balanceEvents().isEmpty())

            // Same balance again → still no event.
            repo.refreshBalance(account.id)
            assertTrue(balanceEvents().isEmpty())

            // A changed balance (simulating on-chain activity) → one event.
            bridge.balanceResult = bridge.balanceResult.copy(freeFlop = "42.5", nonce = 7)
            val updated = repo.refreshBalance(account.id)
            assertEquals("42.5", updated.balance?.freeFlop)
            val events = balanceEvents()
            assertEquals(1, events.size)
            assertEquals(ActivityKinds.NONCE_CHANGED, events.single().kind)
            assertTrue(events.single().detail.contains("42.5"))
        }

    @Test
    fun `createWallet and importWallet log lifecycle events`() =
        runTest {
            val created = repo.createWallet("Main", 12)
            bridge.importWalletAddress = "5GrwmaFNkTzQ2AbCdEfGhY"
            val imported = repo.importWallet("Second", com.secretarrow.flgo.testing.TEST_MNEMONIC_12)

            val kinds = activityDao.observeRecent().first().map { it.kind }
            assertTrue(kinds.contains(ActivityKinds.WALLET_CREATED))
            assertTrue(kinds.contains(ActivityKinds.WALLET_IMPORTED))
            assertEquals(
                created.id,
                activityDao
                    .observeRecent()
                    .first()
                    .first { it.kind == ActivityKinds.WALLET_CREATED }
                    .accountId,
            )
            assertEquals(
                imported.id,
                activityDao
                    .observeRecent()
                    .first()
                    .first { it.kind == ActivityKinds.WALLET_IMPORTED }
                    .accountId,
            )
        }
}
