package com.opsdeck.app.model

import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom

/** How the app lock can be unlocked right now. */
enum class PinState {
    /** No custom PIN was ever set: the well-known default PIN still works (and the app asks for a new one). */
    DEFAULT_PIN,

    /** A custom PIN hash is readable. */
    CUSTOM_PIN,

    /** A custom PIN was set but its hash/length can't be read: fail closed, biometrics/device credential only. */
    UNAVAILABLE
}

/** The PIN of the app lock. Only a hash of it is stored. */
internal class PinStore(private val currentPrefs: () -> SharedPreferences, private val settings: NonSecretSettingsStore) {
    private val prefs: SharedPreferences get() = currentPrefs()

    private val hasReadableHash: Boolean
        get() = !prefs.getString(KEY_HASH, null).isNullOrBlank() && !prefs.getString(KEY_SALT, null).isNullOrBlank()

    /**
     * Installs from before rc.4 have a readable PIN hash but no marker for it. Called once at the start and not in
     * [state], so reading the state never writes settings.
     */
    fun markCustomPin() {
        moveOldPin()
        if (hasReadableHash && !settings.customPinSet) settings.customPinSet = true
    }

    val length: Int
        get() {
            moveOldPin()
            val stored = prefs.getInt(KEY_LENGTH, 0)
            return if (stored in 4..8) stored else 4
        }

    val state: PinState
        get() {
            moveOldPin()
            val storedLength = prefs.getInt(KEY_LENGTH, 0)
            // Without the stored length the keypad cannot know how many digits to take
            if (hasReadableHash) return if (storedLength in 4..8) PinState.CUSTOM_PIN else PinState.UNAVAILABLE
            // Never fall back to the default PIN once a custom one existed (Keystore fallback, quarantined entry);
            // a stored 5-8 digit length without its hash means the same and could never match the default anyway.
            return if (settings.customPinSet || storedLength in 5..8) PinState.UNAVAILABLE else PinState.DEFAULT_PIN
        }

    fun verify(candidate: String): Boolean {
        when (state) {
            PinState.UNAVAILABLE -> return false
            PinState.DEFAULT_PIN -> return MessageDigest.isEqual(candidate.toByteArray(Charsets.UTF_8), DEFAULT_PIN.toByteArray(Charsets.UTF_8))
            PinState.CUSTOM_PIN -> Unit
        }
        val hash = prefs.getString(KEY_HASH, null) ?: return false
        val salt = prefs.getString(KEY_SALT, null) ?: return false
        return try {
            MessageDigest.isEqual(Base64Compat.decode(hash), PinHash.compute(candidate, Base64Compat.decode(salt)))
        } catch (e: Exception) {
            SafeLog.d("PinStore", "Could not check the PIN: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun moveOldPin() {
        val old = prefs.getString(KEY_OLD_PIN, null) ?: return
        if (!prefs.contains(KEY_HASH) && isPin(old)) {
            // Kept while it cannot be stored, or the lock would fall back to the default PIN
            if (!store(old)) return
        }
        prefs.edit().remove(KEY_OLD_PIN).apply()
    }

    /** False when the secure storage did not take the PIN; then nothing says that one is set. */
    fun store(pin: String): Boolean {
        if (!isPin(pin) || SecureStorage.isWriteBlocked) return false
        // An entry that could not be read a moment ago refuses a write. Reading all three first keeps a new salt from
        // ending up next to the old hash, which no PIN would match.
        prefs.getString(KEY_HASH, null)
        prefs.getString(KEY_SALT, null)
        prefs.getInt(KEY_LENGTH, 0)
        val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        val hash = Base64Compat.encodeToString(PinHash.compute(pin, salt))
        val isWritten = try {
            prefs.edit()
                .putString(KEY_HASH, hash)
                .putString(KEY_SALT, Base64Compat.encodeToString(salt))
                .putInt(KEY_LENGTH, pin.length)
                .remove(KEY_OLD_PIN)
                .commit()
        } catch (e: Exception) {
            // Encrypting throws when the Keystore does not answer
            SafeLog.w("PinStore", "Could not save the PIN", e)
            false
        }
        if (!isWritten || prefs.getString(KEY_HASH, null) != hash) return false
        settings.customPinSet = true
        return true
    }

    fun change(from: String, to: String): Boolean = verify(from) && setNew(to)

    /**
     * Sets a new PIN without the current one. Only for flows that already proved the user (unlocked app enabling the
     * lock, or the set-a-PIN prompt right after an unlock). Rejects the default PIN.
     */
    fun setNew(pin: String): Boolean = isAcceptableNewPin(pin) && store(pin)

    fun reset() {
        prefs.edit()
            .remove(KEY_HASH)
            .remove(KEY_SALT)
            .remove(KEY_LENGTH)
            .remove(KEY_OLD_PIN)
            .putInt("pin_failed_attempts", 0)
            .putLong("pin_lockout_until_ms", 0L)
            .apply()
        settings.customPinSet = false
    }

    /** Hash, salt and length exactly as stored, or null when the default PIN is in use. */
    fun export(): Triple<String, String, Int>? {
        moveOldPin()
        val hash = prefs.getString(KEY_HASH, null) ?: return null
        val salt = prefs.getString(KEY_SALT, null) ?: return null
        return Triple(hash, salt, length)
    }

    fun import(hash: String, salt: String, length: Int) {
        prefs.edit()
            .putString(KEY_HASH, hash)
            .putString(KEY_SALT, salt)
            .putInt(KEY_LENGTH, length.coerceIn(4, 8))
            .remove(KEY_OLD_PIN)
            .apply()
        // Without this the default PIN would open the app when the hash cannot be read at the next start
        settings.customPinSet = true
    }

    companion object {
        /** Well-known factory PIN; never accepted as a new PIN. */
        const val DEFAULT_PIN = "1234"

        private const val KEY_HASH = "user_pin_hash_v2"
        private const val KEY_SALT = "user_pin_salt_v2"
        private const val KEY_LENGTH = "user_pin_len_v2"
        private const val KEY_OLD_PIN = "user_pin"

        private fun isPin(text: String): Boolean = text.length in 4..8 && text.all { it in '0'..'9' }

        fun isAcceptableNewPin(pin: String): Boolean = isPin(pin) && pin != DEFAULT_PIN
    }
}
