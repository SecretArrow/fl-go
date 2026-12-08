package com.secretarrow.flgo.feature.wallet

import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.MainDispatcherRule
import com.secretarrow.flgo.testing.TEST_ADDRESS
import com.secretarrow.flgo.testing.testAccount
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BatchCreateViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val walletRepo = FakeWalletRepository()

    @Test
    fun `initial state reads the wallet count and computes the remaining cap`() =
        runTest {
            walletRepo.accountsFlow.value = listOf(testAccount(id = "a"), testAccount(id = "b"))
            val vm = BatchCreateViewModel(walletRepo)

            advanceUntilIdle()
            val state = vm.uiState.value

            assertEquals(2, state.walletCount)
            assertEquals(WalletRepository.MAX_WALLETS, state.maxWallets)
            assertEquals(WalletRepository.MAX_WALLETS - 2, state.remainingToCap)
            assertEquals(10, state.count)
            assertEquals(12, state.words)
            assertEquals("Wallet", state.namePrefix)
            assertTrue(state.canStart)
        }

    @Test
    fun `count selection is coerced into 1 to 50`() =
        runTest {
            val vm = BatchCreateViewModel(walletRepo)

            advanceUntilIdle()
            vm.setCount(0)
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.count)

            vm.setCount(51)
            advanceUntilIdle()
            assertEquals(50, vm.uiState.value.count)

            vm.setCount(23)
            advanceUntilIdle()
            assertEquals(23, vm.uiState.value.count)
            vm.setWords(24)
            advanceUntilIdle()
            assertEquals(24, vm.uiState.value.words)
        }

    @Test
    fun `start is refused at the cap with guidance`() =
        runTest {
            walletRepo.accountsFlow.value = (1..WalletRepository.MAX_WALLETS).map { testAccount(id = "w-$it") }
            val vm = BatchCreateViewModel(walletRepo)

            advanceUntilIdle()
            val state = vm.uiState.value
            assertEquals(0, state.remainingToCap)
            assertFalse(state.canStart)

            vm.start()
            advanceUntilIdle()

            assertEquals(
                "Wallet cap reached — ${WalletRepository.MAX_WALLETS} of ${WalletRepository.MAX_WALLETS} wallets already stored.",
                vm.uiState.value.error,
            )
            assertTrue(walletRepo.createWalletsCalls.isEmpty())
        }

    @Test
    fun `a batch larger than the remaining slots is refused`() =
        runTest {
            walletRepo.accountsFlow.value = (1..999).map { testAccount(id = "w-$it") }
            val vm = BatchCreateViewModel(walletRepo)
            advanceUntilIdle()

            vm.setCount(50)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.canStart)

            vm.start()
            advanceUntilIdle()

            assertEquals("Only 1 wallet slots remain — reduce the batch size.", vm.uiState.value.error)
            assertTrue(walletRepo.createWalletsCalls.isEmpty())
        }

    @Test
    fun `a successful batch is created in chunks of ten`() =
        runTest {
            val vm = BatchCreateViewModel(walletRepo)
            advanceUntilIdle()

            vm.setCount(23)
            vm.setWords(24)
            vm.onNamePrefixChange("Batch")
            advanceUntilIdle()

            vm.start()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf(10 to "Batch", 10 to "Batch", 3 to "Batch"), walletRepo.createWalletsCalls.map { it.first to it.third })
            assertEquals(listOf(24, 24, 24), walletRepo.createWalletsCalls.map { it.second })
            assertEquals(23, state.created)
            assertEquals(23, state.total)
            assertTrue(state.finished)
            assertFalse(state.cancelled)
            assertEquals(23, state.createdCount)
            assertEquals(TEST_ADDRESS, state.firstNewAddress)
            assertEquals(23, walletRepo.accountsFlow.value.size)
        }

    @Test
    fun `cancel stops after the current chunk and reports partial progress`() =
        runTest {
            val gated = GatedWalletRepository(walletRepo)
            val vm = BatchCreateViewModel(gated)
            advanceUntilIdle()

            vm.setCount(20)
            advanceUntilIdle()
            vm.start()
            advanceUntilIdle()
            // The first chunk is suspended inside the gated repository.
            assertTrue(vm.uiState.value.running)

            vm.cancel()
            gated.gate.complete(Unit)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.running)
            assertTrue(state.finished)
            assertTrue(state.cancelled)
            assertEquals(10, state.created)
            assertEquals(10, state.createdCount)
            assertEquals(1, gated.createWalletsCalls.size)
            assertEquals(10, walletRepo.accountsFlow.value.size)
        }

    @Test
    fun `cancel before the first chunk aborts with nothing created`() =
        runTest {
            val vm = BatchCreateViewModel(walletRepo)
            advanceUntilIdle()

            vm.setCount(10)
            advanceUntilIdle()
            vm.start()
            vm.cancel()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.finished)
            assertTrue(state.cancelled)
            assertEquals(0, state.createdCount)
            assertTrue(walletRepo.createWalletsCalls.isEmpty())
        }

    @Test
    fun `a failing chunk surfaces an inline error with partial progress`() =
        runTest {
            val flaky = FailingChunkWalletRepository(walletRepo, failAt = 2)
            val vm = BatchCreateViewModel(flaky)
            advanceUntilIdle()

            vm.setCount(20)
            advanceUntilIdle()
            vm.start()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.running)
            assertTrue(state.finished)
            assertEquals(10, state.created)
            assertEquals(10, state.createdCount)
            assertEquals("Batch creation stopped: disk full.", state.error)
        }

    @Test
    fun `reset returns to the configuration form`() =
        runTest {
            val vm = BatchCreateViewModel(walletRepo)
            advanceUntilIdle()

            vm.setCount(5)
            advanceUntilIdle()
            vm.start()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.finished)

            vm.reset()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.finished)
            assertEquals(0, state.created)
            assertEquals(0, state.total)
            assertNull(state.error)
            assertTrue(state.canStart)
        }
}

/** Delegates everything to [base] but suspends every createWallets call on [gate]. */
private class GatedWalletRepository(
    private val base: FakeWalletRepository,
) : WalletRepository by base {
    val gate = CompletableDeferred<Unit>()
    val createWalletsCalls = mutableListOf<Triple<Int, Int, String>>()

    override suspend fun createWallets(
        count: Int,
        words: Int,
        namePrefix: String,
    ): List<WalletAccount> {
        gate.await()
        createWalletsCalls += Triple(count, words, namePrefix)
        return base.createWallets(count, words, namePrefix)
    }
}

/** Delegates everything to [base] but throws on the [failAt]th createWallets call. */
private class FailingChunkWalletRepository(
    private val base: FakeWalletRepository,
    private val failAt: Int,
) : WalletRepository by base {
    private var calls = 0

    override suspend fun createWallets(
        count: Int,
        words: Int,
        namePrefix: String,
    ): List<WalletAccount> {
        calls += 1
        if (calls >= failAt) throw IOException("disk full")
        return base.createWallets(count, words, namePrefix)
    }
}
