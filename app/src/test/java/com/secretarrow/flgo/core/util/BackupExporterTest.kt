package com.secretarrow.flgo.core.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.secretarrow.flgo.core.crypto.Pbkdf2
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.TEST_MNEMONIC_12
import com.secretarrow.flgo.testing.testAccount
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Round-trip tests for the encrypted backup formats. The crypto here is
 * JVM-only (javax.crypto), so these run as plain Robolectric unit tests:
 * v2 = multi-wallet binary container (PBKDF2-HMAC-SHA512 → AES-256-GCM over
 * JSON), v1 = legacy single-phrase line format kept for the per-account
 * share flow.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class BackupExporterTest {
    @Test
    fun `backup round-trips with the right passphrase`() {
        val phrase = "legal winner thank year wave sausage worth useful legal winner thank yellow"
        val body = BackupExporter.encrypt(phrase, "correct horse battery".toCharArray())

        assertTrue(body.startsWith("FLOP-BACKUP-V1"))
        assertTrue(body.contains("salt:"))
        assertTrue(body.contains("iv:"))
        assertTrue(body.contains("payload:"))
        // The phrase itself must never appear in the backup file.
        assertFalse(body.contains("legal"))
        assertFalse(body.contains("winner"))

        val restored = BackupExporter.decrypt(body, "correct horse battery".toCharArray())
        assertEquals(phrase, restored)
    }

    @Test
    fun `a wrong passphrase fails instead of restoring garbage`() {
        val body = BackupExporter.encrypt("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about", "right".toCharArray())
        assertThrows(Exception::class.java) {
            BackupExporter.decrypt(body, "wrong".toCharArray())
        }
    }

    @Test
    fun `each backup uses a fresh salt and iv`() {
        val phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val a = BackupExporter.encrypt(phrase, "pw".toCharArray())
        val b = BackupExporter.encrypt(phrase, "pw".toCharArray())
        assertFalse(a.lineSequence().first { it.startsWith("salt:") } == b.lineSequence().first { it.startsWith("salt:") })
        assertFalse(a.lineSequence().first { it.startsWith("iv:") } == b.lineSequence().first { it.startsWith("iv:") })
    }

    @Test
    fun `a corrupted or foreign file is rejected`() {
        assertThrows(Exception::class.java) {
            BackupExporter.decrypt("not a backup at all", "pw".toCharArray())
        }
        assertThrows(Exception::class.java) {
            BackupExporter.decrypt("FLOP-BACKUP-V1\nsalt:AAAA\niv:AAAA\npayload:AAAA", "pw".toCharArray())
        }
    }

    // ------------------------------------------------------------------
    // v2 — multi-wallet encrypted backup
    // ------------------------------------------------------------------

    @Test
    fun `v2 export round-trips every wallet with its mnemonic`() =
        runTest {
            val repo = FakeWalletRepository()
            repo.accountsFlow.value =
                listOf(
                    testAccount(id = "a1", name = "Alpha", address = "5Galpha"),
                    testAccount(id = "a2", name = "Beta", address = "5Gbeta"),
                )
            repo.seeds["a1"] = TEST_MNEMONIC_12
            repo.seeds["a2"] = ALTERNATE_MNEMONIC

            val payload = BackupExporter.export(repo, "correct horse battery")

            // Container shape: FLBK2 magic up front; neither phrase in the clear.
            assertEquals("FLBK2", String(payload, 0, 5, Charsets.US_ASCII))
            assertFalse(String(payload, Charsets.US_ASCII).contains("legal"))
            // Every stored wallet was revealed exactly once, in account order.
            assertEquals(listOf("a1", "a2"), repo.revealMnemonicCalls)

            val result = BackupExporter.importBackup(payload, "correct horse battery")
            assertNull(result.error)
            assertEquals(0, result.skippedDuplicates)
            assertEquals(listOf("Alpha", "Beta"), result.imported.map { it.name })
            assertEquals(listOf("5Galpha", "5Gbeta"), result.imported.map { it.address })
            assertEquals(listOf(TEST_MNEMONIC_12, ALTERNATE_MNEMONIC), result.imported.map { it.mnemonic })
            assertTrue(result.imported.all { it.mnemonicWordCount == 12 })
        }

    @Test
    fun `v2 each export uses a fresh salt and iv`() =
        runTest {
            val repo = FakeWalletRepository()
            repo.accountsFlow.value = listOf(testAccount(id = "a1", address = "5Galpha"))
            repo.seeds["a1"] = TEST_MNEMONIC_12

            val first = BackupExporter.export(repo, "pw")
            val second = BackupExporter.export(repo, "pw")

            assertFalse(first.copyOfRange(5, 21).contentEquals(second.copyOfRange(5, 21)))
            assertFalse(first.copyOfRange(21, 33).contentEquals(second.copyOfRange(21, 33)))
        }

    @Test
    fun `v2 wrong passphrase returns a typed error and nothing else`() =
        runTest {
            val repo = FakeWalletRepository()
            repo.accountsFlow.value = listOf(testAccount(id = "a1", address = "5Galpha"))
            repo.seeds["a1"] = TEST_MNEMONIC_12
            val payload = BackupExporter.export(repo, "right")

            val result = BackupExporter.importBackup(payload, "wrong")

            assertEquals(BackupExporter.ERROR_WRONG_PASSPHRASE, result.error)
            assertTrue(result.imported.isEmpty())
            assertEquals(0, result.skippedDuplicates)
        }

    @Test
    fun `v2 tampered payload fails with a typed error`() =
        runTest {
            val repo = FakeWalletRepository()
            repo.accountsFlow.value = listOf(testAccount(id = "a1", address = "5Galpha"))
            repo.seeds["a1"] = TEST_MNEMONIC_12
            val payload = BackupExporter.export(repo, "right")
            val tampered =
                payload.copyOf().also { bytes ->
                    bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x5A).toByte()
                }

            val result = BackupExporter.importBackup(tampered, "right")

            assertEquals(BackupExporter.ERROR_WRONG_PASSPHRASE, result.error)
            assertTrue(result.imported.isEmpty())
        }

    @Test
    fun `v2 foreign or truncated payloads are rejected with typed errors`() {
        val v1Body = BackupExporter.encrypt(TEST_MNEMONIC_12, "pw".toCharArray())

        assertEquals(BackupExporter.ERROR_TRUNCATED, BackupExporter.importBackup(ByteArray(0), "pw").error)
        assertEquals(BackupExporter.ERROR_TRUNCATED, BackupExporter.importBackup(ByteArray(10), "pw").error)
        assertEquals(BackupExporter.ERROR_NOT_A_BACKUP, BackupExporter.importBackup(v1Body.toByteArray(), "pw").error)
        assertEquals(
            BackupExporter.ERROR_NOT_A_BACKUP,
            BackupExporter.importBackup("this is definitely not a FL GO backup file".toByteArray(), "pw").error,
        )
    }

    @Test
    fun `v2 import counts duplicate addresses inside the backup as skipped`() =
        runTest {
            val repo = FakeWalletRepository()
            repo.accountsFlow.value =
                listOf(
                    testAccount(id = "a1", name = "Alpha", address = "5Gdup"),
                    testAccount(id = "a2", name = "Copy", address = "5Gdup"),
                    testAccount(id = "a3", name = "Gamma", address = "5Gother"),
                )
            repo.seeds["a1"] = TEST_MNEMONIC_12
            repo.seeds["a2"] = ALTERNATE_MNEMONIC
            repo.seeds["a3"] = TEST_MNEMONIC_12
            val payload = BackupExporter.export(repo, "pw")

            val result = BackupExporter.importBackup(payload, "pw")

            assertNull(result.error)
            assertEquals(1, result.skippedDuplicates)
            assertEquals(listOf("Alpha", "Gamma"), result.imported.map { it.name })
        }

    @Test
    fun `v2 import skips wallets that already exist on the device`() =
        runTest {
            val repo = FakeWalletRepository()
            repo.accountsFlow.value =
                listOf(
                    testAccount(id = "a1", name = "Alpha", address = "5Galpha"),
                    testAccount(id = "a2", name = "Beta", address = "5Gbeta"),
                )
            repo.seeds["a1"] = TEST_MNEMONIC_12
            repo.seeds["a2"] = ALTERNATE_MNEMONIC
            val payload = BackupExporter.export(repo, "pw")

            val result = BackupExporter.importBackup(payload, "pw", knownAddresses = setOf("5Galpha"))

            assertNull(result.error)
            assertEquals(1, result.skippedDuplicates)
            assertEquals(listOf("Beta"), result.imported.map { it.name })
        }

    @Test
    fun `v2 export of an empty wallet list is still a valid backup`() =
        runTest {
            val payload = BackupExporter.export(FakeWalletRepository(), "pw")

            val result = BackupExporter.importBackup(payload, "pw")

            assertNull(result.error)
            assertTrue(result.imported.isEmpty())
            assertEquals(0, result.skippedDuplicates)
        }

    @Test
    fun `v2 import checks the version field`() {
        val v3 = craftV2Payload("""{"version":3,"createdAt":0,"wallets":[]}""", "pw")
        assertEquals(BackupExporter.ERROR_UNSUPPORTED_VERSION, BackupExporter.importBackup(v3, "pw").error)

        // The same body with version 2 decodes fine (an empty, valid backup).
        val v2 = craftV2Payload("""{"version":2,"createdAt":0,"wallets":[]}""", "pw")
        val result = BackupExporter.importBackup(v2, "pw")
        assertNull(result.error)
        assertTrue(result.imported.isEmpty())
    }

    @Test
    fun `v2 import rejects malformed backup contents`() {
        val missingWallets = craftV2Payload("""{"version":2,"createdAt":0}""", "pw")
        assertEquals(BackupExporter.ERROR_MALFORMED, BackupExporter.importBackup(missingWallets, "pw").error)

        val blankAddress =
            craftV2Payload(
                "{\"version\":2,\"createdAt\":0,\"wallets\":[{" +
                    "\"name\":\"A\",\"address\":\"\",\"publicKeyHex\":\"\"," +
                    "\"mnemonicWordCount\":12,\"mnemonic\":\"$TEST_MNEMONIC_12\"}]}",
                "pw",
            )
        assertEquals(BackupExporter.ERROR_MALFORMED, BackupExporter.importBackup(blankAddress, "pw").error)

        val wrongWordCount =
            craftV2Payload(
                "{\"version\":2,\"createdAt\":0,\"wallets\":[{" +
                    "\"name\":\"A\",\"address\":\"5Ga\",\"publicKeyHex\":\"\"," +
                    "\"mnemonicWordCount\":24,\"mnemonic\":\"$TEST_MNEMONIC_12\"}]}",
                "pw",
            )
        assertEquals(BackupExporter.ERROR_MALFORMED, BackupExporter.importBackup(wrongWordCount, "pw").error)
    }
}

private const val ALTERNATE_MNEMONIC =
    "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

private val craftRandom = SecureRandom()

/**
 * Re-implements the v2 container spec from scratch (magic + salt + IV +
 * AES-256-GCM over [json] with PBKDF2-HMAC-SHA512) so the version/schema
 * tests can craft otherwise-valid payloads without touching the production
 * code path under test.
 */
private fun craftV2Payload(
    json: String,
    passphrase: String,
): ByteArray {
    val salt = ByteArray(16).also(craftRandom::nextBytes)
    val iv = ByteArray(12).also(craftRandom::nextBytes)
    val key =
        SecretKeySpec(
            Pbkdf2.hmacSha512(passphrase.toByteArray(Charsets.UTF_8), 210_000, 32, salt),
            "AES",
        )
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
    return "FLBK2".toByteArray(Charsets.US_ASCII) + salt + iv + cipher.doFinal(json.toByteArray(Charsets.UTF_8))
}
