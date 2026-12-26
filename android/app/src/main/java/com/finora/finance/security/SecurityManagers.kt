package com.finora.finance.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class BackupEnvelope(
    val format: String = "FINORA_BACKUP",
    val schemaVersion: Int = 3,
    val appVersion: String = "1.1.0",
    val exportedAt: Long,
    val currency: String = "IDR",
    val encrypted: Boolean,
    val saltBase64: String? = null,
    val ivBase64: String? = null,
    val checksumSha256: String,
    val payloadJson: String? = null,
    val ciphertextBase64: String? = null
)

object BackupCryptoManager {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun createEnvelope(payloadJson: String, passphrase: String?): String {
        val checksum = sha256Hex(payloadJson.toByteArray(Charsets.UTF_8))
        val now = System.currentTimeMillis()
        val env = if (!passphrase.isNullOrBlank()) {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val key = deriveAesKey(passphrase.toCharArray(), salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
            val encrypted = cipher.doFinal(payloadJson.toByteArray(Charsets.UTF_8))
            BackupEnvelope(
                exportedAt = now,
                encrypted = true,
                saltBase64 = Base64.getEncoder().encodeToString(salt),
                ivBase64 = Base64.getEncoder().encodeToString(iv),
                checksumSha256 = checksum,
                ciphertextBase64 = Base64.getEncoder().encodeToString(encrypted)
            )
        } else {
            BackupEnvelope(
                exportedAt = now,
                encrypted = false,
                checksumSha256 = checksum,
                payloadJson = payloadJson
            )
        }
        return json.encodeToString(env)
    }

    fun validateAndDecrypt(rawEnvelopeJson: String, passphrase: String?): Result<String> = runCatching {
        val env = json.decodeFromString<BackupEnvelope>(rawEnvelopeJson)
        require(env.format == "FINORA_BACKUP" && env.schemaVersion in 1..3) {
            "Format atau versi cadangan tidak didukung."
        }
        val plain = if (env.encrypted) {
            require(!passphrase.isNullOrBlank()) { "Kata sandi cadangan wajib diisi." }
            val salt = Base64.getDecoder().decode(requireNotNull(env.saltBase64))
            val iv = Base64.getDecoder().decode(requireNotNull(env.ivBase64))
            val ct = Base64.getDecoder().decode(requireNotNull(env.ciphertextBase64))
            val key = deriveAesKey(passphrase.toCharArray(), salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            }
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } else {
            requireNotNull(env.payloadJson) { "Muatan cadangan kosong." }
        }
        val actualHash = sha256Hex(plain.toByteArray(Charsets.UTF_8))
        require(actualHash == env.checksumSha256) { "Checksum SHA-256 tidak cocok (berkas rusak)." }
        plain
    }

    private fun deriveAesKey(passphrase: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, 120_000, 256)
        val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
