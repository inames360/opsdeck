package com.opsdeck.app.model

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import com.opsdeck.app.config.PersistedStoreRegistry
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The encrypted storage for passwords, keys and server links, opened once per process because that takes the Android
 * Keystore a moment.
 *
 * The Keystore can fail to answer, right after the phone starts for example. Then nothing secret is saved anywhere, and
 * the app looks as if none was stored. It tries again by itself, so that lasts seconds and not until the next start.
 */
internal object SecureStorage {
    private val RETRY_AFTER_MS = longArrayOf(5_000L, 15_000L, 30_000L)

    @Volatile
    private var opened: SharedPreferences? = null

    @Volatile
    private var openedFor: Int = 0

    /** The Keystore did not answer, so what is saved now goes into a file of its own without encryption. */
    @Volatile
    var isFallbackActive: Boolean = false
        private set

    /** Secrets are refused while this is true. */
    @Volatile
    var isWriteBlocked: Boolean = false
        private set

    @Volatile
    private var retryAtMs = 0L

    @Volatile
    private var failedRetries = 0
    private val isRetrying = AtomicBoolean(false)
    private val retryThread = Executors.newSingleThreadExecutor { task -> Thread(task, "secure-storage").apply { isDaemon = true } }

    /** The storage as it can be used now. While it is blocked, every use may start a new try in the background. */
    fun open(context: Context): SharedPreferences {
        val app = context.applicationContext ?: context
        val prefs = opened?.takeIf { openedFor == System.identityHashCode(app) } ?: openFirst(app)
        if (prefs is SecretBlockingSharedPreferences) retryIfDue(app)
        return prefs
    }

    @Synchronized
    private fun openFirst(app: Context): SharedPreferences {
        val id = System.identityHashCode(app)
        opened?.takeIf { openedFor == id }?.let { return it }
        return createWithRetry(app, isTestEnvironment = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)).also {
            failedRetries = 0
            retryAtMs = SystemClock.elapsedRealtime() + RETRY_AFTER_MS.first()
            opened = it
            openedFor = id
            VpnSettingsStore.forget()
        }
    }

    private fun create(app: Context): SharedPreferences = KeystoreEncryptedPrefs.create(app, PersistedStoreRegistry.SECURE)

    private fun retryIfDue(app: Context) {
        if (SystemClock.elapsedRealtime() < retryAtMs || !isRetrying.compareAndSet(false, true)) return
        retryThread.execute {
            try {
                retry(app)
            } finally {
                isRetrying.set(false)
            }
        }
    }

    /** Tries once more. Returns whether the storage works now. */
    internal fun retry(app: Context, factory: () -> SharedPreferences = { create(app) }): Boolean {
        val encrypted = try {
            factory()
        } catch (e: Exception) {
            failedRetries++
            retryAtMs = SystemClock.elapsedRealtime() + RETRY_AFTER_MS[failedRetries.coerceAtMost(RETRY_AFTER_MS.size - 1)]
            SafeLog.w("SecureStorage", "The secure storage still does not answer (try $failedRetries)", e)
            return false
        }
        // The VPN settings in memory are the defaults. Nothing may save them over the real ones
        VpnSettingsStore.replaceStorage {
            opened = encrypted
            openedFor = System.identityHashCode(app)
            isFallbackActive = false
            isWriteBlocked = false
        }
        SafeLog.w("SecureStorage", "The secure storage works again")
        return true
    }

    internal fun createWithRetry(
        context: Context,
        isTestEnvironment: Boolean,
        factory: () -> SharedPreferences = { create(context) }
    ): SharedPreferences {
        var lastError: Exception? = null
        repeat(2) { attempt ->
            try {
                val encrypted = factory()
                isFallbackActive = false
                isWriteBlocked = false
                return encrypted
            } catch (e: Exception) {
                lastError = e
                if (attempt == 0) {
                    Thread.sleep(300)
                    SafeLog.w("SecureStorage", "The secure storage did not open; trying once more", e)
                }
            }
        }
        SafeLog.e("SecureStorage", "The secure storage does not open; secrets are not saved until it does", lastError)
        isFallbackActive = true
        val fallback = context.getSharedPreferences(PersistedStoreRegistry.SECURE_FALLBACK, Context.MODE_PRIVATE)
        isWriteBlocked = !isTestEnvironment
        return if (isTestEnvironment) fallback else SecretBlockingSharedPreferences(fallback)
    }
}
