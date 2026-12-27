package com.opsdeck.app.vpn

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.opsdeck.app.model.SafeLog

/** How the app's last process ended, as Android 11 and later remember it. */
internal data class AppExit(
    val atMs: Long,
    val reason: String,
    /** Android or the maker's battery manager ended it; not the user, an update or a crash. */
    val isBySystem: Boolean
) {
    companion object {
        private const val TAG = "AppExit"

        fun latest(context: Context): AppExit? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            return try {
                val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                manager?.getHistoricalProcessExitReasons(null, 0, 0)
                    ?.filter { it.processName == context.packageName }
                    ?.maxByOrNull { it.timestamp }
                    ?.let { of(it.timestamp, it.reason, it.description.orEmpty()) }
            } catch (e: RuntimeException) {
                // Some phones refuse the question
                SafeLog.d(TAG, "exit reasons: ${e.message}")
                null
            }
        }

        @RequiresApi(Build.VERSION_CODES.R)
        internal fun of(atMs: Long, reason: Int, description: String): AppExit {
            val (text, isBySystem) = when (reason) {
                ApplicationExitInfo.REASON_LOW_MEMORY -> "memory was low" to true
                ApplicationExitInfo.REASON_SIGNALED -> "stopped by the system" to true
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too much power or memory" to true
                ApplicationExitInfo.REASON_FREEZER -> "it was frozen in the background" to true
                ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "a part of Android it uses stopped" to true
                ApplicationExitInfo.REASON_OTHER -> "stopped by the system" to true
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "it crashed" to false
                ApplicationExitInfo.REASON_ANR -> "it did not respond" to false
                ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "it was updated" to false
                // Before Android 14 an update counts as this too
                ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user, by an update or by a cleaner app" to false
                else -> "reason $reason" to false
            }
            return AppExit(atMs, if (description.isBlank()) text else "$text (${description.take(80)})", isBySystem)
        }
    }
}
