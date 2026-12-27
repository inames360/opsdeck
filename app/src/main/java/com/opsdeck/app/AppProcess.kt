package com.opsdeck.app

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File

/** The app has a second process, for server tests only. It must not touch the settings or start anything else. */
internal object AppProcess {
    fun isMain(context: Context): Boolean = name() == context.packageName

    private fun name(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
        // Ends with zeros
        else File("/proc/self/cmdline").readText().substringBefore('\u0000').trim()
}
