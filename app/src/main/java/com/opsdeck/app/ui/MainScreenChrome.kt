package com.opsdeck.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.opsdeck.app.model.AppVersion
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.theme.AppColors

/**
 * Enforces Recents screenshot protection (API 33+) while App Lock is enabled and
 * `FLAG_SECURE` whenever the lock screen is active.
 */
@Composable
internal fun MainScreenSecurityWindowEffect(
    context: Context,
    isLockEnabled: Boolean,
    isLocked: Boolean
) {
    DisposableEffect(context, isLockEnabled, isLocked) {
        val activity = context.findHostActivity()
        if (activity != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { activity.setRecentsScreenshotEnabled(!isLockEnabled) }
            }
            if (isLocked) {
                activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

/**
 * Top bar chrome for [MainScreen], switching cleanly between Settings back-bar and
 * the main tabbed [AppTopBar].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MainScreenTopBar(
    context: Context,
    terminalFullScreenActive: Boolean,
    showSettings: Boolean,
    currentTab: NavTab,
    onlineCount: Int,
    totalNodes: Int,
    incidentCount: Int,
    isRefreshing: Boolean,
    onCloseSettings: () -> Unit,
    onRefresh: () -> Unit,
    onOpenAlerts: () -> Unit,
    onOpenSettings: () -> Unit
) {
    if (terminalFullScreenActive) {
        return
    }
    if (showSettings) {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = {
                IconButton(onClick = onCloseSettings) {
                    Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = AppColors.background)
        )
    } else {
        AppTopBar(
            title = currentTab.title,
            version = if (currentTab == NavTab.DASHBOARD) AppVersion.getCurrentVersion(context) else null,
            subtitle = buildString {
                append("$onlineCount/$totalNodes online")
                if (incidentCount > 0) append(" · $incidentCount alert${if (incidentCount == 1) "" else "s"}")
            },
            isRefreshing = isRefreshing,
            alertCount = incidentCount,
            onRefresh = onRefresh,
            onOpenAlerts = onOpenAlerts,
            onOpenSettings = onOpenSettings
        )
    }
}

/**
 * Full-screen modal [Dialog] hosting [SecurityLockScreen] above any open sheets or dialogs
 * with [SecureFlagPolicy.SecureOn].
 */
@Composable
internal fun MainScreenLockDialogOverlay(
    expectedPinLength: Int,
    onVerifyPin: (String) -> Boolean,
    onUnlockSuccess: () -> Unit
) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            securePolicy = SecureFlagPolicy.SecureOn
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            color = AppColors.background
        ) {
            SecurityLockScreen(
                expectedPinLength = expectedPinLength,
                onVerifyPin = onVerifyPin,
                onUnlockSuccess = onUnlockSuccess
            )
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
