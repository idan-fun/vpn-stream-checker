package com.streamchecker.vpn.sync

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class EncryptedEnvelope(
    val ivBase64: String,
    val ciphertextBase64: String
)

/**
 * Local-LAN authenticated encryption (PBKDF2-HMAC-SHA256 + AES-256-GCM)
 * so WireGuard private keys and IPTV URLs are never sent in plaintext over Wi-Fi.
 */
object SyncCrypto {

    private const val PBKDF2_ITERATIONS = 10_000
    private const val KEY_BITS = 256
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val SALT_BYTES = 16

    private val rng = SecureRandom()

    fun generatePin(): String {
        val code = rng.nextInt(10_000)
        return String.format(java.util.Locale.US, "%04d", code)
    }

    fun generateSalt(): ByteArray = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }

    fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decodeBase64(text: String): ByteArray = Base64.getDecoder().decode(text.trim())

    fun encrypt(plaintext: String, pin: String, salt: ByteArray): EncryptedEnvelope {
        val key = deriveKey(pin.trim(), salt)
        val iv = ByteArray(GCM_IV_BYTES).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return EncryptedEnvelope(
            ivBase64 = encodeBase64(iv),
            ciphertextBase64 = encodeBase64(cipherBytes)
        )
    }

    fun decrypt(envelope: EncryptedEnvelope, pin: String, salt: ByteArray): String {
        val key = deriveKey(pin.trim(), salt)
        val iv = decodeBase64(envelope.ivBase64)
        val cipherBytes = decodeBase64(envelope.ciphertextBase64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(cipherBytes)
        return String(plainBytes, Charsets.UTF_8)
    }

    private fun deriveKey(pin: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }
}
