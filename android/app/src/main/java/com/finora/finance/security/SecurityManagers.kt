package com.finora.finance.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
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

interface PinManagerContract {
    fun setPin(pin: String)
    fun verifyPin(candidate: String, nowMillis: Long = System.currentTimeMillis()): Boolean
    fun hasPinConfigured(): Boolean
    fun getFailedAttempts(): Int
    fun getLockoutRemainingSec(nowMillis: Long = System.currentTimeMillis()): Int
    fun clearPin()
}

/**
 * Manages salted PBKDF2-HMAC-SHA256 PIN hashing, failed-attempt cooldowns,
 * and Android Keystore-backed EncryptedSharedPreferences.
 */
class PinSecurityManager(context: Context) : PinManagerContract {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyGenParameterSpec(
                KeyGenParameterSpec.Builder(
                    MasterKey.DEFAULT_MASTER_KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            .build()
        EncryptedSharedPreferences.create(
            context,
            "finora_pin_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    internal data class PreparedPinMaterial(
        val hashBase64: String,
        val saltBase64: String
    )

    internal fun preparePinMaterial(pin: String): PreparedPinMaterial {
        require(pin.length in 4..8 && pin.all { it.isDigit() }) { "PIN harus 4-8 digit." }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2(pin.toCharArray(), salt)
        return PreparedPinMaterial(
            hashBase64 = Base64.getEncoder().encodeToString(hash),
            saltBase64 = Base64.getEncoder().encodeToString(salt)
        )
    }

    internal fun commitPreparedPinMaterial(material: PreparedPinMaterial) {
        prefs.edit()
            .putString(KEY_HASH, material.hashBase64)
            .putString(KEY_SALT, material.saltBase64)
            .putInt(KEY_FAILED, 0)
            .putLong(KEY_LOCKED_UNTIL, 0L)
            .apply()
    }

    internal fun matchesPreparedPinMaterial(material: PreparedPinMaterial): Boolean {
        val storedHash = prefs.getString(KEY_HASH, null) ?: return false
        val storedSalt = prefs.getString(KEY_SALT, null) ?: return false
        return MessageDigest.isEqual(
            storedHash.toByteArray(Charsets.UTF_8),
            material.hashBase64.toByteArray(Charsets.UTF_8)
        ) && MessageDigest.isEqual(
            storedSalt.toByteArray(Charsets.UTF_8),
            material.saltBase64.toByteArray(Charsets.UTF_8)
        )
    }

    override fun setPin(pin: String) {
        commitPreparedPinMaterial(preparePinMaterial(pin))
    }

    override fun verifyPin(candidate: String, nowMillis: Long): Boolean {
        val lockedUntil = prefs.getLong(KEY_LOCKED_UNTIL, 0L)
        if (lockedUntil > nowMillis) return false

        val storedHash = prefs.getString(KEY_HASH, null) ?: return false
        val storedSalt = prefs.getString(KEY_SALT, null) ?: return false
        val computed = pbkdf2(candidate.toCharArray(), Base64.getDecoder().decode(storedSalt))
        val matches = MessageDigest.isEqual(computed, Base64.getDecoder().decode(storedHash))

        if (matches) {
            prefs.edit().putInt(KEY_FAILED, 0).putLong(KEY_LOCKED_UNTIL, 0L).apply()
            return true
        }
        val attempts = prefs.getInt(KEY_FAILED, 0) + 1
        val cooldownSec = if (attempts >= 5) minOf(300, 30 * (attempts - 4)) else 0
        val nextLock = if (cooldownSec > 0) nowMillis + cooldownSec * 1000L else 0L
        prefs.edit().putInt(KEY_FAILED, attempts).putLong(KEY_LOCKED_UNTIL, nextLock).apply()
        return false
    }

    override fun hasPinConfigured(): Boolean =
        !prefs.getString(KEY_HASH, null).isNullOrBlank() &&
            !prefs.getString(KEY_SALT, null).isNullOrBlank()

    override fun getFailedAttempts(): Int = prefs.getInt(KEY_FAILED, 0)

    override fun getLockoutRemainingSec(nowMillis: Long): Int {
        val lockedUntil = prefs.getLong(KEY_LOCKED_UNTIL, 0L)
        if (lockedUntil <= nowMillis) return 0
        return ((lockedUntil - nowMillis + 999L) / 1000L).toInt().coerceAtLeast(0)
    }

    override fun clearPin() {
        prefs.edit().clear().apply()
    }

    private fun pbkdf2(pin: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin, salt, 100_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    companion object {
        private const val KEY_HASH = "pin_hash"
        private const val KEY_SALT = "pin_salt"
        private const val KEY_FAILED = "pin_failed"
        private const val KEY_LOCKED_UNTIL = "pin_locked_until"
    }
}

interface BiometricAuthenticator {
    fun canAuthenticate(context: Context): Boolean
    fun prompt(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    )
}

object BiometricAuthHelper : BiometricAuthenticator {
    override fun canAuthenticate(context: Context): Boolean {
        val manager = BiometricManager.from(context)
        return manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    override fun prompt(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Buka Kunci FINORA")
            .setSubtitle("Gunakan biometrik perangkat untuk membuka catatan keuangan")
            .setNegativeButtonText("Gunakan PIN")
            .build()
        prompt.authenticate(info)
    }
}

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
