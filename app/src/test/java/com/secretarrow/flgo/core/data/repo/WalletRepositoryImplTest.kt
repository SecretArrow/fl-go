package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.crypto.CryptoVault
import com.secretarrow.flgo.core.data.db.ActivityEventDao
import com.secretarrow.flgo.core.data.db.FaucetClaimEntity
import com.secretarrow.flgo.core.data.db.FlDatabase
import com.secretarrow.flgo.core.data.db.WalletAccountEntity
import com.secretarrow.flgo.core.data.db.WalletDao
import com.secretarrow.flgo.core.data.db.WalletSecretEntity
import com.secretarrow.flgo.testing.FakeCryptoVault
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.TEST_MNEMONIC_12
import com.secretarrow.flgo.testing.newTestDataStore
import com.secretarrow.flgo.testing.testBalance
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [WalletRepositoryImpl] against a REAL in-memory Room database (wallet +
 * activity tables in one `FlDatabase`), a deterministic fake vault and a fake
 * core bridge — no Android Keystore, no network, no JNI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WalletRepositoryImplTest {
    private lateinit var bridge: FakeFlCoreBridge
    private lateinit var vault: CryptoVault
    private lateinit var db: FlDatabase
    private lateinit var walletDao: WalletDao
    private lateinit var activityDao: ActivityEventDao
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var repo: WalletRepositoryImpl

    @Before
    fun setUp() {
        bridge = FakeFlCoreBridge()
        vault = FakeCryptoVault()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlDatabase::class.java).allowMainThreadQueries().build()
        walletDao = db.walletDao()
        activityDao = db.activityEventDao()
        dataStore = newTestDataStore("wallet-room")
        repo = WalletRepositoryImpl(walletDao, bridge, vault, dataStore, activityDao, db, Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `createWallet stores a Room row with an encrypted seed and activates it`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            assertEquals(listOf(12), bridge.generateMnemonicCalls)
            assertEquals(listOf(TEST_MNEMONIC_12), bridge.importWalletCalls)
            assertEquals("Main", account.name)
            assertEquals(bridge.importWalletAddress, account.address)
            assertEquals(12, account.mnemonicWordCount)
            assertEquals(64, account.publicKeyHex.length)
            assertEquals(0, account.orderIndex)
            assertEquals(account, repo.activeAccount.first())
            assertEquals(1, repo.walletCount())
            assertEquals(listOf(account), repo.accounts.first())
            assertNotNull(walletDao.get(account.id))
            assertNotNull(walletDao.getSecret(account.id))
            assertEquals(1, activityDao.observeRecent().first().count { it.kind == ActivityKinds.WALLET_CREATED })
        }

    @Test
    fun `createWallet defaults the name to the next account number`() =
        runTest {
            assertEquals("Account 1", repo.createWallet("  ", 12).name)
        }

    @Test
    fun `the seed phrase is stored encrypted and revealMnemonic round-trips it`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            val seedBlob = walletDao.getSecret(account.id)!!.seedBlob

            assertFalse("seed must not be stored in plain text", seedBlob.decodeToString().contains(TEST_MNEMONIC_12))
            assertEquals(TEST_MNEMONIC_12, repo.revealMnemonic(account.id))
        }

    @Test
    fun `createWallet rejects a duplicate address`() =
        runTest {
            repo.createWallet("First", 12)

            assertFlCoreFailure("This wallet is already on this device") { repo.createWallet("Second", 12) }
            assertEquals(1, repo.walletCount())
        }

    @Test
    fun `importWallet verifies the phrase first and stores the account`() =
        runTest {
            val account = repo.importWallet("Imported", TEST_MNEMONIC_12)

            assertEquals(listOf(TEST_MNEMONIC_12), bridge.verifyMnemonicCalls)
            assertEquals("Imported", account.name)
            assertEquals(12, account.mnemonicWordCount)
            assertEquals(TEST_MNEMONIC_12, repo.revealMnemonic(account.id))
        }

    @Test
    fun `importWallet rejects an invalid recovery phrase`() =
        runTest {
            bridge.verifyMnemonicResult = false

            assertFlCoreFailure("Invalid recovery phrase") { repo.importWallet("Bad", "not a valid phrase") }
            assertEquals(0, repo.walletCount())
        }

    @Test
    fun `importWallet rejects a duplicate address`() =
        runTest {
            repo.importWallet("First", TEST_MNEMONIC_12)

            assertFlCoreFailure("This wallet is already on this device") { repo.importWallet("Second", TEST_MNEMONIC_12) }
            assertEquals(1, repo.walletCount())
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
            assertEquals(second.id, repo.activeAccount.first()?.id)
            assertEquals(listOf(second.id), repo.accounts.first().map { it.id })
        }

    @Test
    fun `rename updates the stored name and ignores blank names`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            repo.rename(account.id, "  Savings  ")
            assertEquals("Savings", repo.getAccount(account.id)?.name)

            repo.rename(account.id, "   ")
            assertEquals("Savings", repo.getAccount(account.id)?.name)
        }

    @Test
    fun `delete removes the account row, the secret and the activity log`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            repo.did(account.id)
            repo.didSign(account.id, "gm")

            repo.delete(account.id)

            assertNull(walletDao.get(account.id))
            assertNull(walletDao.getSecret(account.id))
            assertTrue(activityDao.observeRecent().first().isEmpty())
            assertFlCoreFailure("No recovery phrase stored for this account") { repo.revealMnemonic(account.id) }
        }

    @Test
    fun `delete also removes the faucet claim history of the account`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            db.faucetClaimDao().insert(
                FaucetClaimEntity(
                    accountId = account.id,
                    address = account.address,
                    nonce = "0xabc",
                    signatureHex = "ff00",
                    requestedAtEpochMs = 0L,
                    outcomeKind = "Granted",
                    amountFlop = 10,
                ),
            )
            assertEquals(1, db.faucetClaimDao().countForAccount(account.id))

            repo.delete(account.id)

            assertNull(walletDao.get(account.id))
            assertNull(walletDao.getSecret(account.id))
            assertEquals(0, db.faucetClaimDao().countForAccount(account.id))
            assertTrue(activityDao.observeRecent().first().isEmpty())
        }

    @Test
    fun `refreshBalance caches the fresh balance on the wallet row`() =
        runTest {
            val account = repo.createWallet("Main", 12)
            bridge.balanceResult = testBalance(address = account.address, freeFlop = "42.5", nonce = 9)

            val refreshed = repo.refreshBalance(account.id)

            assertEquals("42.5", refreshed.balance?.freeFlop)
            assertEquals(9L, refreshed.balance?.nonce)
            val row = walletDao.get(account.id)!!
            assertEquals("42.5", row.balanceFreeFlop)
            assertEquals("0", row.balanceReservedFlop)
            assertEquals(9L, row.balanceNonce)
            assertNotNull(row.balanceUpdatedAt)
            assertEquals("42.5", repo.getAccount(account.id)?.balance?.freeFlop)
            assertEquals(listOf(account.address), bridge.balanceCalls)
        }

    @Test
    fun `refreshBalance fails for an unknown account`() =
        runTest {
            assertFlCoreFailure("Account not found") { repo.refreshBalance("does-not-exist") }
        }

    @Test
    fun `refreshBalance records nonce and balance changes in the activity log`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            suspend fun balanceEvents() =
                activityDao.observeRecent().first().filter {
                    it.kind in setOf(ActivityKinds.BALANCE_CHANGED, ActivityKinds.NONCE_CHANGED)
                }

            // First refresh establishes the baseline silently (no balance event).
            repo.refreshBalance(account.id)
            assertTrue(balanceEvents().isEmpty())

            // Same balance again → still no event.
            repo.refreshBalance(account.id)
            assertTrue(balanceEvents().isEmpty())

            // Changed free balance + nonce → one NONCE_CHANGED event (nonce wins).
            bridge.balanceResult = bridge.balanceResult.copy(freeFlop = "42.5", nonce = 7)
            assertEquals("42.5", repo.refreshBalance(account.id).balance?.freeFlop)
            val nonceEvent = balanceEvents().single()
            assertEquals(ActivityKinds.NONCE_CHANGED, nonceEvent.kind)
            assertTrue(nonceEvent.detail.contains("42.5"))

            // Free-balance-only change → one BALANCE_CHANGED event.
            bridge.balanceResult = bridge.balanceResult.copy(freeFlop = "50")
            repo.refreshBalance(account.id)
            assertEquals(1, balanceEvents().count { it.kind == ActivityKinds.NONCE_CHANGED })
            assertEquals(1, balanceEvents().count { it.kind == ActivityKinds.BALANCE_CHANGED })
        }

    @Test
    fun `createWallets enforces the hard cap and reports the remaining allowance`() =
        runTest {
            prefillWallets(5)

            assertFlCoreFailure("Wallet limit reached (1000); remaining allowance: 995") {
                repo.createWallets(996, 12, "Batch")
            }
            assertEquals(5, repo.walletCount())
        }

    @Test
    fun `createWallet refuses beyond the hard cap too`() =
        runTest {
            prefillWallets(WalletRepository.MAX_WALLETS)

            assertFlCoreFailure("Wallet limit reached (1000); remaining allowance: 0") {
                repo.createWallet("One too many", 12)
            }
            assertEquals(WalletRepository.MAX_WALLETS, repo.walletCount())
        }

    @Test
    fun `createWallets fills the wallet list exactly to the cap of 1000`() =
        runTest {
            bridge.uniqueWallets = true
            prefillWallets(5)

            val created = repo.createWallets(995, 12, "Batch")

            assertEquals(995, created.size)
            assertEquals(995, created.map { it.address }.toSet().size)
            assertEquals(1000, repo.walletCount())
            assertEquals(1000, repo.accounts.first().size)

            assertFlCoreFailure("Wallet limit reached (1000); remaining allowance: 0") {
                repo.createWallets(1, 12, "Batch")
            }
        }

    @Test
    fun `createWallets does not steal the active wallet`() =
        runTest {
            val active = repo.createWallet("Main", 12)
            bridge.uniqueWallets = true

            val created = repo.createWallets(3, 12, "Batch")

            assertEquals(3, created.size)
            assertEquals(active.id, repo.activeAccount.first()?.id)
            assertEquals(listOf(0, 1, 2, 3), repo.accounts.first().map { it.orderIndex })
            assertEquals("Batch 2", created.first().name)
        }

    @Test
    fun `createWallets activates the first wallet when none existed`() =
        runTest {
            bridge.uniqueWallets = true

            val created = repo.createWallets(2, 12, "Batch")

            assertEquals(created.first().id, repo.activeAccount.first()?.id)
        }

    @Test
    fun `every wallet of a batch owns a unique seed phrase`() =
        runTest {
            bridge.uniqueWallets = true

            val created = repo.createWallets(5, 12, "Batch")
            val seeds = created.map { repo.revealMnemonic(it.id) }

            assertEquals(5, seeds.size)
            assertEquals(5, seeds.toSet().size)
            assertTrue(seeds.all { it.isNotEmpty() })
        }

    @Test
    fun `a duplicate address inside a batch is skipped without failing the batch`() =
        runTest {
            val active = repo.createWallet("Main", 12)

            // Fixed-address mode: every batch attempt duplicates the existing wallet.
            val created = repo.createWallets(3, 12, "Dup")

            assertTrue(created.isEmpty())
            assertEquals(1, repo.walletCount())
            assertEquals(active.id, repo.activeAccount.first()?.id)
        }

    @Test
    fun `small batches log one wallet-created event per wallet`() =
        runTest {
            bridge.uniqueWallets = true

            val created = repo.createWallets(3, 12, "Batch")
            val events = activityDao.observeRecent().first()

            assertEquals(3, events.size)
            assertTrue(events.all { it.kind == ActivityKinds.WALLET_CREATED })
            assertTrue(events.all { it.detail == "Wallet created in the app" })
            assertEquals(created.map { it.id }.toSet(), events.map { it.accountId }.toSet())
        }

    @Test
    fun `large batches log a single summary event instead of flooding the log`() =
        runTest {
            bridge.uniqueWallets = true

            repo.createWallets(30, 12, "Batch")

            val events = activityDao.observeRecent().first()
            assertEquals(1, events.size)
            assertEquals(ActivityKinds.WALLET_CREATED, events.single().kind)
            assertEquals("Batch created 30 wallets (12 words each)", events.single().detail)
        }

    @Test
    fun `did is created lazily once per account and stored encrypted`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            assertEquals(bridge.didResult, repo.did(account.id))
            assertEquals(bridge.didResult, repo.did(account.id))
            assertEquals(1, bridge.createDidCalls)

            val didBlob = walletDao.getSecret(account.id)!!.didBlob!!
            assertFalse(didBlob.decodeToString().contains("did:key"))
            assertTrue(vault.decrypt(didBlob).decodeToString().contains("did:key:z6MkTest"))
        }

    @Test
    fun `each account owns its own DID identity`() =
        runTest {
            val a = repo.createWallet("A", 12)
            bridge.importWalletAddress = "5GrwmaFNkTzQ2AbCdEfGhX"
            val b = repo.importWallet("B", TEST_MNEMONIC_12)

            repo.did(a.id)
            repo.did(b.id)

            assertEquals(2, bridge.createDidCalls)
            assertNotNull(walletDao.getSecret(a.id)!!.didBlob)
            assertNotNull(walletDao.getSecret(b.id)!!.didBlob)
        }

    @Test
    fun `didSign and technocoreSayUrl delegate to the bridge with the account DID`() =
        runTest {
            val account = repo.createWallet("Main", 12)

            assertEquals("test-signature", repo.didSign(account.id, "gm FLOP"))
            val url = repo.technocoreSayUrl(account.id, room = "flop", nick = "anon", text = "gm FLOP")
            assertTrue(url.contains("technocore.chat/r/flop"))
        }

    @Test
    fun `createWallets is cancellable between chunks`() =
        runTest {
            bridge.uniqueWallets = true

            val job = launch(start = CoroutineStart.UNDISPATCHED) { repo.createWallets(100, 12, "Batch") }
            job.cancel()
            job.join()

            assertTrue("cancellation must stop the batch early", repo.walletCount() < 100)
        }

    /** Runs [block] and asserts it fails with exactly [expectedMessage]. */
    private suspend fun assertFlCoreFailure(
        expectedMessage: String,
        block: suspend () -> Unit,
    ) {
        try {
            block()
            error("expected FlCoreException: $expectedMessage")
        } catch (expected: FlCoreException) {
            assertEquals(expectedMessage, expected.message)
        }
    }

    /** Inserts [count] bare wallet rows directly through the DAO (cap tests). */
    private suspend fun prefillWallets(count: Int) {
        repeat(count) { index ->
            walletDao.insertWalletWithSecret(
                WalletAccountEntity(
                    id = "prefill-$index",
                    name = "Prefill $index",
                    address = "5PrefillAddress$index",
                    publicKeyHex = "",
                    mnemonicWordCount = 12,
                    createdAt = 0L,
                    orderIndex = index,
                ),
                WalletSecretEntity(accountId = "prefill-$index", seedBlob = byteArrayOf(index.toByte())),
            )
        }
    }
}
