package com.opsdeck.app

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import android.graphics.Color
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.StrictMode
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import com.opsdeck.app.ui.MainScreen
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectLeakedSqlLiteObjects()
                    .penaltyLog()
                    .build()
            )
        }
        com.opsdeck.app.model.SafeLog.init(applicationContext)
        com.opsdeck.app.model.SshRuntimeContext.ensureInitialized(applicationContext)
        enableEdgeToEdge()
        val container = com.opsdeck.app.model.AppContainer.get(applicationContext)
        // First launch of a fresh install: import the flavor's bundled seed-config.json before any screen reads data
        val isFresh = com.opsdeck.app.config.BuiltInSeed.isFreshInstall(applicationContext)
        com.opsdeck.app.config.BuiltInSeed.ensureApplied(applicationContext)
        com.opsdeck.app.model.AppMode.setUp(applicationContext, isFresh)
        val prefs = container.securityPreferences
        AppWarmUp.start(applicationContext)
        // Android starts a closed app again with the old intent. That is not another tap on the notification
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) readRequestedPage(intent)
        setContent {
            var themeMode by remember { mutableStateOf(ThemeMode.fromStored(prefs.themeMode)) }
            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // Keep status/navigation bar icons legible when the in-app theme differs from the system theme
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_NAV_SCRIM, DARK_NAV_SCRIM) { darkTheme }
                )
                onDispose {}
            }
            OpsDeckTheme(themeMode = themeMode) {
                MainScreen(
                    themeMode = themeMode,
                    onThemeModeChange = {
                        themeMode = it
                        prefs.themeMode = it.name
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readRequestedPage(intent)
    }

    /** From a notification about the servers. Read once, so turning the phone does not open the page again. */
    private fun readRequestedPage(from: Intent) {
        val name = from.getStringExtra(EXTRA_OPEN_PAGE) ?: return
        from.removeExtra(EXTRA_OPEN_PAGE)
        requestedPage.value = ServerPage.entries.find { it.name == name }
    }

    /** What a notification about the servers opens. */
    enum class ServerPage { ALERTS, SERVICES }

    override fun onResume() {
        super.onResume()
        com.opsdeck.app.model.AppContainer.get(applicationContext).ssh.onAppForegrounded()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The clipboard can be read only with the focus
        if (hasFocus) com.opsdeck.app.ui.components.ShareUtils.clearExpiredClip(this)
    }

    companion object {
        private const val EXTRA_OPEN_PAGE = "open_page"

        /** Opens the app with [page], after the PIN if the servers are locked. */
        fun pageIntent(context: Context, page: ServerPage): Intent = Intent(context, MainActivity::class.java).putExtra(EXTRA_OPEN_PAGE, page.name)

        /** The screen sets it back once the page is open. */
        internal val requestedPage = MutableStateFlow<ServerPage?>(null)
        private val LIGHT_NAV_SCRIM = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
        private val DARK_NAV_SCRIM = Color.argb(0x80, 0x1B, 0x1B, 0x1B)
    }
}
