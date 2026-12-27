package com.opsdeck.app.model

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter
import java.security.NoSuchAlgorithmException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** PBKDF2 with HMAC-SHA-256 for the PIN of the app lock. */
internal object PinHash {
    private const val ITERATIONS = 120_000
    private const val BITS = 256

    fun compute(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } catch (e: NoSuchAlgorithmException) {
            SafeLog.d("PinHash", "Using Bouncy Castle: ${e.javaClass.simpleName}")
            computePortable(pin, salt)
        } finally {
            spec.clearPassword()
        }
    }

    /** Android 7 lacks the algorithm. The result is the same, so a PIN stays valid after a system update. */
    fun computePortable(pin: String, salt: ByteArray): ByteArray =
        PKCS5S2ParametersGenerator(SHA256Digest()).run {
            init(pin.toByteArray(Charsets.UTF_8), salt, ITERATIONS)
            (generateDerivedParameters(BITS) as KeyParameter).key
        }
}
