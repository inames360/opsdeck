package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.KeyStoreException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Pluggable AEAD cipher backend for [KeystoreEncryptedPrefs].
 * Production uses [AndroidKeystoreAesGcmBackend] (hardware-backed Android Keystore AES-256-GCM);
 * pure-JVM tests can inject [SoftwareAesGcmBackend] without requiring Robolectric or Keystore stubs.
 */
internal interface PrefsCipherBackend {
    fun encrypt(plaintext: String): String

    /** Null when [stored] can never be read again. Throws when it cannot be read now, but maybe later. */
    fun decrypt(stored: String): String?
}

internal object AesGcmWireFormat {
    const val PREFIX = "enc_v1:"
    const val IV_LENGTH_BYTES = 12
    const val TAG_LENGTH_BITS = 128

    fun encode(iv: ByteArray, cipherBytes: ByteArray): String {
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        return PREFIX + Base64Compat.encodeToString(combined)
    }

    fun decode(stored: String): Pair<ByteArray, ByteArray>? {
        if (!stored.startsWith(PREFIX)) return null
        val payload = runCatching { Base64Compat.decode(stored.removePrefix(PREFIX)) }.getOrNull() ?: return null
        if (payload.size <= IV_LENGTH_BYTES) return null
        val iv = payload.copyOfRange(0, IV_LENGTH_BYTES)
        val cipherBytes = payload.copyOfRange(IV_LENGTH_BYTES, payload.size)
        return iv to cipherBytes
    }
}

internal class AndroidKeystoreAesGcmBackend(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : PrefsCipherBackend {

    @Volatile
    private var cachedKey: SecretKey? = null
    private val keyLock = Any()

    private fun getOrCreateSecretKey(forceRecreate: Boolean = false): SecretKey {
        if (!forceRecreate) {
            cachedKey?.let { return it }
        }
        return synchronized(keyLock) {
            if (!forceRecreate) {
                cachedKey?.let { return@synchronized it }
            }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (forceRecreate) {
                runCatching { keyStore.deleteEntry(keyAlias) }
                cachedKey = null
            } else {
                val existing = try {
                    keyStore.getKey(keyAlias, null) as? SecretKey
                } catch (e: UnrecoverableKeyException) {
                    // Android also reports a busy Keystore this way, and a new key makes everything stored unreadable
                    if (!isKeyLost(e)) throw e
                    SafeLog.w("KeystoreEncryptedPrefs", "Keystore key is lost; making a new one", e)
                    runCatching { keyStore.deleteEntry(keyAlias) }
                    null
                }
                if (existing != null) {
                    cachedKey = existing
                    return@synchronized existing
                }
            }

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            generator.generateKey().also { cachedKey = it }
        }
    }

    override fun encrypt(plaintext: String): String {
        val bytes = plaintext.toByteArray(Charsets.UTF_8)
        return try {
            retryKeystore { encryptOnce(bytes, forceRecreate = false) }
        } catch (e: java.security.GeneralSecurityException) {
            if (!isKeyLost(e)) throw e
            // Keystore alias invalidated (e.g., OS/Keystore reset): regenerate key once so storage stays encrypted.
            SafeLog.w("KeystoreEncryptedPrefs", "Keystore key invalidated during encrypt; regenerating alias", e)
            encryptOnce(bytes, forceRecreate = true)
        }
    }

    private fun encryptOnce(bytes: ByteArray, forceRecreate: Boolean): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey(forceRecreate))
        val cipherBytes = cipher.doFinal(bytes)
        return AesGcmWireFormat.encode(cipher.iv, cipherBytes)
    }

    override fun decrypt(stored: String): String? {
        if (!stored.startsWith(AesGcmWireFormat.PREFIX)) return stored
        val (iv, cipherBytes) = AesGcmWireFormat.decode(stored) ?: return null
        return try {
            retryKeystore {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(forceRecreate = false), GCMParameterSpec(AesGcmWireFormat.TAG_LENGTH_BITS, iv))
                String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            }
        } catch (e: AEADBadTagException) {
            SafeLog.w("KeystoreEncryptedPrefs", "Entry was written with another key", e)
            null
        } catch (e: java.security.GeneralSecurityException) {
            if (isKeyLost(e)) null else throw e
        }
    }

    /** The Keystore is a service of its own that can be busy or restarting, right after a wake-up for example. */
    private fun <T> retryKeystore(block: () -> T): T {
        for (waitMs in KEYSTORE_RETRY_MS) {
            try {
                return block()
            } catch (e: AEADBadTagException) {
                throw e
            } catch (e: java.security.GeneralSecurityException) {
                if (isKeyLost(e)) throw e
                SafeLog.w("KeystoreEncryptedPrefs", "Keystore did not answer; trying again", e)
            } catch (e: java.security.ProviderException) {
                SafeLog.w("KeystoreEncryptedPrefs", "Keystore did not answer; trying again", e)
            }
            cachedKey = null
            Thread.sleep(waitMs)
        }
        return block()
    }

    private fun isKeyLost(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(5).any { cause ->
            cause is KeyPermanentlyInvalidatedException ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && cause is KeyStoreException && cause.numericErrorCode in LOST_KEY_CODES)
        }

    private companion object {
        val LOST_KEY_CODES = setOf(KeyStoreException.ERROR_KEY_CORRUPTED, KeyStoreException.ERROR_KEY_DOES_NOT_EXIST)
        val KEYSTORE_RETRY_MS = listOf(50L, 250L)
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "opsdeck_aes256_gcm_master"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

internal class SoftwareAesGcmBackend(
    private val secretKey: SecretKey,
    private val random: SecureRandom = SecureRandom()
) : PrefsCipherBackend {

    override fun encrypt(plaintext: String): String {
        val iv = ByteArray(AesGcmWireFormat.IV_LENGTH_BYTES).apply { random.nextBytes(this) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(AesGcmWireFormat.TAG_LENGTH_BITS, iv))
        val cipherBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return AesGcmWireFormat.encode(iv, cipherBytes)
    }

    override fun decrypt(stored: String): String? {
        if (!stored.startsWith(AesGcmWireFormat.PREFIX)) return stored
        val (iv, cipherBytes) = AesGcmWireFormat.decode(stored) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(AesGcmWireFormat.TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }.getOrNull()
    }
}

/**
 * Direct Android Keystore AES-256-GCM [SharedPreferences] wrapper replacing deprecated
 * `androidx.security:security-crypto:1.0.0`.
 *
 * Each preference value is encrypted independently with a fresh 96-bit GCM IV and 128-bit
 * authentication tag. Corrupted individual entries degrade cleanly to caller defaults without
 * crashing the app or wiping unrelated preferences.
 */
class KeystoreEncryptedPrefs internal constructor(
    private val delegate: SharedPreferences,
    private val backend: PrefsCipherBackend
) : SharedPreferences {

    /**
     * In-memory decoded value cache eliminating repeated Android Keystore Binder IPC on the
     * main thread after the first read of each preference key.
     */
    private val decodedCache = ConcurrentHashMap<String, Pair<String, String>>()
    private val quarantinedCount = java.util.concurrent.atomic.AtomicInteger(0)

    /** Entries that could not be read this time. They stay stored, and nothing based on their absence replaces them. */
    private val unreadable: MutableSet<String> = ConcurrentHashMap.newKeySet()

    internal fun isUnreadableNow(key: String): Boolean = key in unreadable

    internal fun unreadableKeys(): Set<String> = unreadable.toSet()

    internal fun quarantinedEntryCount(): Int = quarantinedCount.get()

    private fun readDecrypted(key: String?): String? {
        if (key == null) return null
        val raw = delegate.getString(key, null) ?: run {
            decodedCache.remove(key)
            return null
        }
        decodedCache[key]?.let { (cachedRaw, cachedPlain) ->
            if (cachedRaw == raw) return cachedPlain
        }
        val result = runCatching { backend.decrypt(raw) }.onFailure { e ->
            SafeLog.w("KeystoreEncryptedPrefs", "Cannot read '$key' now; keeping it", e)
            decodedCache.remove(key)
            unreadable.add(key)
            return null
        }
        unreadable.remove(key)
        val decoded = result.getOrNull() ?: run {
            decodedCache.remove(key)
            if (raw.startsWith(AesGcmWireFormat.PREFIX)) {
                quarantinedCount.incrementAndGet()
                SafeLog.w("KeystoreEncryptedPrefs", "Quarantining unreadable encrypted entry '$key'")
                delegate.edit().remove(key).apply()
            }
            return null
        }
        decodedCache[key] = raw to decoded
        return decoded
    }

    override fun getAll(): MutableMap<String, *> {
        val result = LinkedHashMap<String, Any?>()
        delegate.all.forEach { (key, value) ->
            val decoded = if (value is String) readDecrypted(key) else value
            if (decoded != null) result[key] = decoded
        }
        return result
    }

    override fun getString(key: String?, defValue: String?): String? =
        readDecrypted(key) ?: defValue

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
        val raw = readDecrypted(key) ?: return defValues
        if (raw.isEmpty()) return mutableSetOf()
        return raw.split('\u001F').toMutableSet()
    }

    override fun getInt(key: String?, defValue: Int): Int =
        readDecrypted(key)?.toIntOrNull() ?: defValue

    override fun getLong(key: String?, defValue: Long): Long =
        readDecrypted(key)?.toLongOrNull() ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float =
        readDecrypted(key)?.toFloatOrNull() ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        when (readDecrypted(key)) {
            "true" -> true
            "false" -> false
            else -> defValue
        }

    override fun contains(key: String?): Boolean = key != null && delegate.contains(key)

    override fun edit(): SharedPreferences.Editor = EncryptedEditor(delegate.edit(), backend, decodedCache, ::isStaleWrite)

    /**
     * True for a value that was made while the stored one could not be read: it comes from the defaults and would
     * replace the real one, such as all VPN servers. An entry that stays unreadable while the Keystore works is lost.
     */
    private fun isStaleWrite(key: String): Boolean {
        if (key !in unreadable) return false
        val stillThere = readDecrypted(key) != null
        unreadable.remove(key)
        if (stillThere) SafeLog.w("KeystoreEncryptedPrefs", "Kept the stored '$key': it can be read again")
        return stillThere
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        delegate.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {
        delegate.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private class EncryptedEditor(
        private val editor: SharedPreferences.Editor,
        private val backend: PrefsCipherBackend,
        private val cache: ConcurrentHashMap<String, Pair<String, String>>,
        private val isStaleWrite: (String) -> Boolean
    ) : SharedPreferences.Editor {
        private val pendingPuts = LinkedHashMap<String, Pair<String, String>>()
        private val pendingRemovals = LinkedHashSet<String>()
        private var clearRequested = false

        private fun stagePut(key: String, plainValue: String) {
            val encrypted = backend.encrypt(plainValue)
            if (isStaleWrite(key)) return
            editor.putString(key, encrypted)
            pendingRemovals.remove(key)
            pendingPuts[key] = encrypted to plainValue
        }

        private fun stageRemove(key: String) {
            editor.remove(key)
            pendingPuts.remove(key)
            pendingRemovals.add(key)
        }

        private fun syncCache() {
            if (clearRequested) cache.clear()
            pendingRemovals.forEach { cache.remove(it) }
            pendingPuts.forEach { (k, v) -> cache[k] = v }
        }

        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            if (key == null) return this
            if (value == null) stageRemove(key) else stagePut(key, value)
            return this
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
            if (key == null) return this
            if (values == null) stageRemove(key) else stagePut(key, values.joinToString("\u001F"))
            return this
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
            if (key != null) stagePut(key, value.toString())
            return this
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
            if (key != null) stagePut(key, value.toString())
            return this
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
            if (key != null) stagePut(key, value.toString())
            return this
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
            if (key != null) stagePut(key, value.toString())
            return this
        }

        override fun remove(key: String?): SharedPreferences.Editor {
            if (key != null) stageRemove(key)
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            editor.clear()
            clearRequested = true
            pendingPuts.clear()
            pendingRemovals.clear()
            return this
        }

        override fun commit(): Boolean {
            val ok = editor.commit()
            if (ok) syncCache()
            return ok
        }

        override fun apply() {
            syncCache()
            editor.apply()
        }
    }

    companion object {
        fun create(context: Context, fileName: String): SharedPreferences {
            val appCtx = context.applicationContext ?: context
            val backend = AndroidKeystoreAesGcmBackend()
            // Verify Keystore cipher round-trip once up front so failures trigger explicit fallback immediately.
            val probe = backend.encrypt("ok")
            check(backend.decrypt(probe) == "ok") { "Android Keystore AES-GCM self-test failed" }
            val backing = appCtx.getSharedPreferences(fileName, Context.MODE_PRIVATE)
            return KeystoreEncryptedPrefs(backing, backend)
        }
    }
}
