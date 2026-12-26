package com.opsdeck.app.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import org.robolectric.Shadows.shadowOf

/** Puts apps (package to name) on the test phone. */
internal fun installApps(context: Context, vararg apps: Pair<String, String>) = apps.forEach { (id, label) ->
    shadowOf(context.packageManager).installPackage(
        PackageInfo().apply {
            packageName = id
            applicationInfo = ApplicationInfo().apply {
                packageName = id
                nonLocalizedLabel = label
                name = label
            }
        }
    )
}
