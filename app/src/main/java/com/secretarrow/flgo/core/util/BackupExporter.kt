package com.secretarrow.flgo.core.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted wallet backups.
 *
 * A backup is a self-contained file the user can store anywhere (cloud drive,
 * SD card, messenger to themselves). The recovery phrase is sealed with
 * AES-256-GCM under a key derived from the backup passphrase with PBKDF2
 * (210k iterations, aligned with OWASP 2023 guidance for PBKDF2-HMAC-SHA256),
 * so a leaked backup file alone reveals nothing.
 *
 * Format (versioned, line-oriented for easy inspection):
 * ```
 * FLOP-BACKUP-V1
 * salt:<base64>            (16 bytes, per-backup)
 * iv:<base64>              (12 bytes, per-backup)
 * payload:<base64>         (AES-GCM ciphertext+tag)
 * ```
 *
 * Restoring = re-deriving the key from the passphrase and decrypting the
 * payload, which the app does through the standard import flow (the payload
 * is the plain 12/24-word BIP39 phrase).
 */
object BackupExporter {
    private const val HEADER = "FLOP-BACKUP-V1"
    private const val PBKDF2_ITERATIONS = 210_000
    private const val KEY_BITS = 256

    /** Derives the AES key from passphrase + salt using PBKDF2-HMAC-SHA256. */
    fun deriveKey(
        passphrase: CharArray,
        salt: ByteArray,
    ): SecretKeySpec {
        val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec =
            javax.crypto.spec.PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_BITS)
        val key = factory.generateSecret(spec)
        return SecretKeySpec(key.encoded, "AES")
    }

    /** Encrypts the recovery phrase into the V1 backup file body. */
    fun encrypt(
        phrase: String,
        passphrase: CharArray,
        random: SecureRandom = SecureRandom(),
    ): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(128, iv))
        val payload = cipher.doFinal(phrase.toByteArray(Charsets.UTF_8))
        return buildString {
            append(HEADER)
            append('\n')
            append("salt:").append(android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
            append('\n')
            append("iv:").append(android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP))
            append('\n')
            append("payload:").append(android.util.Base64.encodeToString(payload, android.util.Base64.NO_WRAP))
            append('\n')
        }
    }

    /** Decrypts a V1 backup produced by [encrypt]; throws on wrong passphrase or corruption. */
    fun decrypt(
        body: String,
        passphrase: CharArray,
    ): String {
        val lines = body.trim().lines()
        require(lines.isNotEmpty() && lines[0] == HEADER) { "not a FLOP backup file" }
        val salt =
            android.util.Base64.decode(
                lines.firstOrNull { it.startsWith("salt:") }?.removePrefix("salt:")
                    ?: error("missing salt"),
                android.util.Base64.NO_WRAP,
            )
        val iv =
            android.util.Base64.decode(
                lines.firstOrNull { it.startsWith("iv:") }?.removePrefix("iv:")
                    ?: error("missing iv"),
                android.util.Base64.NO_WRAP,
            )
        val payload =
            android.util.Base64.decode(
                lines.firstOrNull { it.startsWith("payload:") }?.removePrefix("payload:")
                    ?: error("missing payload"),
                android.util.Base64.NO_WRAP,
            )
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(payload), Charsets.UTF_8)
    }

    /**
     * Writes the encrypted backup to this app's cache and hands it to the
     * system share sheet through FileProvider. The file name carries the
     * account name so users can tell backups apart in their drive.
     */
    fun shareEncryptedBackup(
        context: Context,
        accountName: String,
        phrase: String,
        passphrase: CharArray,
    ): Boolean =
        runCatching {
            val safeName = accountName.ifBlank { "wallet" }.replace(Regex("[^A-Za-z0-9_-]"), "-").take(24)
            val file = File(context.cacheDir, "flop-backup-$safeName.txt")
            file.writeText(encrypt(phrase, passphrase))
            val uri =
                FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    file,
                )
            val send =
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            context.startActivity(Intent.createChooser(send, "Encrypted wallet backup"))
            true
        }.getOrDefault(false)

    /** Plain-text address book export (addresses + names only, never secrets). */
    fun shareAddressBook(
        context: Context,
        json: String,
    ): Boolean =
        runCatching {
            val file = File(context.cacheDir, "flop-address-book.json")
            file.writeText(json)
            val uri =
                FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    file,
                )
            val send =
                Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            context.startActivity(Intent.createChooser(send, "Address book"))
            true
        }.getOrDefault(false)
}
