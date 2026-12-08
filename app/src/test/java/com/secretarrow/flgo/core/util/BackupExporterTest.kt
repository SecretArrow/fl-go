package com.secretarrow.flgo.core.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Round-trip tests for the encrypted backup format. The crypto here is
 * JVM-only (javax.crypto), so these run as plain Robolectric unit tests.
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
}
