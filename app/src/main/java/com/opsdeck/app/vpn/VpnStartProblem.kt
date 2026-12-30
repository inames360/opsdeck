package com.opsdeck.app.vpn

import android.content.Context
import androidx.annotation.StringRes
import com.opsdeck.app.R

/** Why the VPN did not start. [log] is the exact reason for the event list; [text] tells the user what to do. */
internal class VpnStartProblem(val log: String, val text: String) {

    companion object {
        /** What is wrong with [profile] before anything is started, or null. */
        fun find(context: Context, profile: VpnProfile, isAdBlockOnly: Boolean): VpnStartProblem? {
            fun problem(log: String, @StringRes textRes: Int, vararg args: Any) = VpnStartProblem(log, context.getString(textRes, *args))
            if (!isAdBlockOnly) {
                if (profile.vlessUri.isBlank()) return problem("This server has no link", R.string.vpn_err_no_link, profile.name)
                if (XrayConfigBuilder.parseProxyUri(profile.vlessUri) == null) {
                    return problem("The link of this server cannot be read", R.string.vpn_err_bad_link, profile.name)
                }
                VpnServerSwitchEngine.unsupportedReason(profile)?.let { return problem(it, R.string.vpn_server_unsupported, profile.name, it) }
            }
            return if (XrayCoreBridge.isCoreAvailable()) null
            else problem("Xray-core library unavailable (${XrayCoreBridge.coreVersion()})", R.string.vpn_err_no_engine)
        }

        /** The start itself failed with [error]. */
        fun of(context: Context, error: Throwable?): VpnStartProblem = VpnStartProblem(
            log = error?.localizedMessage ?: "Xray start failed",
            text = context.getString(if (error is VpnConsentRequiredException) R.string.vpn_err_permission else R.string.vpn_err_start)
        )
    }
}
