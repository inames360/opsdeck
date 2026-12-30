package com.opsdeck.app.model

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-based authenticated encryption used for `opsdeck-config` secrets:
 * PBKDF2-HMAC-SHA256 ([PBKDF2_ITERATIONS] iterations, 16-byte salt) -> AES-256-GCM (12-byte IV, 128-bit tag).
 * Wrong passwords and tampering both surface as [javax.crypto.AEADBadTagException] from [open].
 */
object PasswordAead {
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val GCM_TAG_BITS = 128
    /** For new files. Each file says its own number, so files of older versions still open, and older versions open these. */
    const val PBKDF2_ITERATIONS = 600_000
    /** What a file without a number was made with. */
    const val FIRST_PBKDF2_ITERATIONS = 100_000
    const val KEY_BITS = 256
    const val KDF_NAME = "PBKDF2WithHmacSHA256"
    const val CIPHER_NAME = "AES/GCM/NoPadding"

    class Sealed(val salt: ByteArray, val iv: ByteArray, val ciphertext: ByteArray)

    fun seal(
        plaintext: ByteArray,
        password: String,
        aad: ByteArray? = null,
        iterations: Int = PBKDF2_ITERATIONS
    ): Sealed {
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val key = deriveAesKey(password, salt, iterations)
        val cipher = Cipher.getInstance(CIPHER_NAME)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return Sealed(salt, iv, cipher.doFinal(plaintext))
    }

    fun open(
        sealed: Sealed,
        password: String,
        aad: ByteArray? = null,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        require(sealed.salt.size == SALT_BYTES && sealed.iv.size == IV_BYTES) { "Corrupted cryptographic header" }
        val key = deriveAesKey(password, sealed.salt, iterations)
        val cipher = Cipher.getInstance(CIPHER_NAME)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, sealed.iv))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(sealed.ciphertext)
    }

    fun deriveAesKey(password: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): SecretKeySpec {
        require(iterations in 1..10_000_000) { "Unsupported PBKDF2 iteration count" }
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        val keyBytes = try {
            val factory = try {
                SecretKeyFactory.getInstance(KDF_NAME)
            } catch (e: java.security.NoSuchAlgorithmException) {
                throw IllegalStateException("Encrypted backups need Android 8.0 or newer on this device", e)
            }
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
        return try {
            SecretKeySpec(keyBytes, "AES")
        } finally {
            keyBytes.fill(0)
        }
    }
}
