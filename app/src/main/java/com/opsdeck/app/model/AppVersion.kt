package com.opsdeck.app.model

import android.content.Context
import com.opsdeck.app.BuildConfig

/** The version of this build. `versionName` in `app/build.gradle.kts` is the only place that says it. */
object AppVersion {

    val BUILD_VERSION: String = "v" + BuildConfig.VERSION_NAME

    /** Also notes that this version ran here: a fresh install has no such note, see [com.opsdeck.app.config.BuiltInSeed]. */
    fun getCurrentVersion(context: Context): String {
        runCatching {
            val prefs = AppContainer.get(context).securityPreferences
            if (prefs.savedAppVersion != BUILD_VERSION) prefs.savedAppVersion = BUILD_VERSION
        }.onFailure { SafeLog.w("AppVersion", "Could not note the version", it) }
        return BUILD_VERSION
    }
}
