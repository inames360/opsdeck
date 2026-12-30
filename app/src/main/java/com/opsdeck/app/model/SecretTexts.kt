package com.opsdeck.app.model

import android.content.SharedPreferences
import com.google.gson.reflect.TypeToken

/** The texts in the [SecureStorage], and what to do when one of them cannot be read. */
internal class SecretTexts(private val currentPrefs: () -> SharedPreferences) {
    val prefs: SharedPreferences get() = currentPrefs()

    operator fun get(key: String): String = prefs.getString(key, null).orEmpty()

    operator fun set(key: String, value: String) = prefs.edit().putString(key, value).apply()

    /** It is stored, but the Keystore does not answer right now: it is not "none", so nothing may replace it. */
    fun isUnreadable(key: String): Boolean = prefs.let { it.contains(key) && (it as? KeystoreEncryptedPrefs)?.isUnreadableNow(key) == true }

    /** Some saved secret exists but cannot be read at the moment. */
    fun isAnyUnreadable(): Boolean =
        // Reading everything finds out what cannot be read; the result has only the rest
        SecureStorage.isWriteBlocked || (prefs as? KeystoreEncryptedPrefs)?.apply { all }?.unreadableKeys().orEmpty().isNotEmpty()

    /** What is broken is copied to a key of its own, because the next save replaces the text. [what] names it in the log. */
    inline fun <reified T> read(key: String, raw: String, what: String): SavedJson.Saved<T> =
        SavedJson.read(raw, object : TypeToken<T>() {}.type, what) { broken ->
            if (prefs.getString(key + "_broken", null) != broken) this[key + "_broken"] = broken
        }
}

/**
 * A value made from the storage once and then kept in memory. It belongs to the storage it was read from, so nothing of
 * a storage that did not answer is left once the real one opens.
 */
internal class ReadOnce<T : Any> {
    private class Read<T>(val from: SharedPreferences, val value: T)

    @Volatile
    private var last: Read<T>? = null

    operator fun get(from: SharedPreferences): T? = last?.takeIf { it.from === from }?.value

    operator fun set(from: SharedPreferences, value: T) {
        last = Read(from, value)
    }

    fun forget() {
        last = null
    }
}
