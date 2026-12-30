package com.opsdeck.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import java.util.WeakHashMap

/**
 * No screenshots, screen recordings or previews of the window while this is on the page. The lock screen and a page with
 * keys can ask for it at the same time, so the window opens up again when the last one is gone.
 */
@Composable
internal fun BlockScreenshots(isOn: Boolean = true) {
    val context = LocalContext.current
    DisposableEffect(context, isOn) {
        val window = if (isOn) context.findHostActivity()?.window else null
        window?.let(SecureWindows::add)
        onDispose { window?.let(SecureWindows::remove) }
    }
}

/** Main thread only, like all work on windows. */
internal object SecureWindows {
    private val askedBy = WeakHashMap<Window, Int>()

    fun add(window: Window) {
        askedBy[window] = (askedBy[window] ?: 0) + 1
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun remove(window: Window) {
        val left = (askedBy[window] ?: 0) - 1
        if (left > 0) {
            askedBy[window] = left
        } else {
            askedBy.remove(window)
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

internal tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
