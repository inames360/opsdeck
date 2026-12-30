package com.opsdeck.app.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.opsdeck.app.R
import com.opsdeck.app.model.QrCodeDecoder
import com.opsdeck.app.model.SafeLog
import com.opsdeck.app.ui.vpn.ConnectCheck
import com.opsdeck.app.ui.vpn.LinkImport
import com.opsdeck.app.ui.vpn.VpnAddField
import com.opsdeck.app.ui.vpn.VpnAddNotice
import com.opsdeck.app.ui.vpn.VpnPage
import com.opsdeck.app.ui.vpn.VpnPageStack
import com.opsdeck.app.ui.vpn.VpnServerActions
import com.opsdeck.app.ui.vpn.VpnViewModel
import com.opsdeck.app.ui.vpn.alreadySavedText
import com.opsdeck.app.vpn.DEFAULT_FLEET_VPN_PROFILES
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.withPickedServer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Says something in the language of the page. */
internal class VpnMessages(val context: Context, private val resources: Resources, val messenger: AppMessenger?) {
    fun text(@StringRes textRes: Int, vararg args: Any): String =
        if (args.isEmpty()) resources.getString(textRes) else resources.getString(textRes, *args)

    fun show(text: String, level: FeedbackLevel) = messenger.notify(context, text, level)
}

/** Starts the tunnel, at once or after the answer to Android's question about the VPN. */
internal class VpnTunnelStart(
    private val viewModel: VpnViewModel,
    private val pending: PendingVpnStart,
    private val messages: VpnMessages,
    private val notificationPermission: ActivityResultLauncher<String>
) {
    fun start(profileId: String?, honorSwitchRule: Boolean) {
        if (profileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) {
            pending.adsOnlyAskedAt = OpsDeckVpnService.state.value
            // Leave adBlockEnabled alone: it is the VPN's AdBlock switch (VPN Only vs VPN + AdBlock)
            viewModel.persistSettings(viewModel.uiState.value.settings.copy(adBlockOnlyMode = true), markDirtyIfConnected = false)
        }
        viewModel.clearPendingConfigChanges()
        OpsDeckVpnService.startVpn(messages.context, profileId, honorSwitchRule = honorSwitchRule)
        askForNotifications()
    }

    fun waitForAnswer(profileId: String, honorSwitchRule: Boolean) {
        pending.profileId = profileId
        pending.honorSwitchRule = honorSwitchRule
    }

    fun onAnswer(isAllowed: Boolean) {
        if (isAllowed) start(pending.profileId, pending.honorSwitchRule)
        else messages.show(messages.text(R.string.vpn_permission_denied), FeedbackLevel.WARNING)
        pending.profileId = null
    }

    /** From Android 13 on, so that the VPN notification with its Disconnect action is visible. */
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(messages.context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Everything that starts, stops or restarts the tunnel from the VPN pages. */
internal class VpnTunnelActions(
    private val viewModel: VpnViewModel,
    private val pages: VpnPageStack,
    private val messages: VpnMessages,
    private val tunnelStart: VpnTunnelStart,
    private val askForVpn: (Intent) -> Unit
) {
    /**
     * [picked]: the user chose this server, so an automatic rule must not replace it later.
     * [isRestart]: the server in use starts again. It may be a backup, so the user's own choice stays as it is.
     */
    fun connect(profileId: String?, honorSwitchRule: Boolean = true, picked: Boolean = false, isRestart: Boolean = false) {
        when (val check = viewModel.prepareConnect(profileId, honorSwitchRule, picked, isRestart)) {
            ConnectCheck.NoServer -> {
                messages.show(messages.text(R.string.vpn_add_first), FeedbackLevel.WARNING)
                pages.open(VpnPage.SERVER)
            }
            is ConnectCheck.NeedsLink -> {
                messages.show(messages.text(R.string.vpn_needs_uri, check.server.name), FeedbackLevel.WARNING)
                pages.open(VpnPage.SERVER)
            }
            is ConnectCheck.Unsupported ->
                messages.show(messages.text(R.string.vpn_server_unsupported, check.server.name, check.reason), FeedbackLevel.ERROR)
            is ConnectCheck.Ready ->
                if (check.usesAndroidVpn) startWhenAllowed(check.profileId, honorSwitchRule) else tunnelStart.start(check.profileId, honorSwitchRule)
        }
    }

    fun startAdsOnly() = startWhenAllowed(OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY, honorSwitchRule = false)

    fun leaveAdsOnly() {
        viewModel.persistSettings(viewModel.uiState.value.settings.copy(adBlockOnlyMode = false), markDirtyIfConnected = false)
        if (OpsDeckVpnService.state.value.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY) stop()
        messages.show(messages.text(R.string.vpn_adonly_disabled), FeedbackLevel.INFO)
    }

    fun stop() = OpsDeckVpnService.stopVpn(messages.context)

    /** Restarts the running mode with the saved settings: Block Ad Only stays Block Ad Only. */
    fun applyChanges() {
        val live = OpsDeckVpnService.state.value
        when {
            !isActive(live.state) -> return
            live.activeProfileId == OpsDeckVpnService.PROFILE_ID_ADBLOCK_ONLY -> startAdsOnly()
            else -> connect(live.activeProfileId, honorSwitchRule = false, isRestart = true)
        }
    }

    fun changeNow(updated: VpnSettings) {
        viewModel.persistSettings(updated)
        applyChanges()
    }

    /** For the recovery page and a saved edit: neither chooses another server or ends Ads only. */
    fun reconnect(profileId: String?) = when {
        isActive(OpsDeckVpnService.state.value.state) -> applyChanges()
        viewModel.uiState.value.settings.adBlockOnlyMode -> startAdsOnly()
        else -> connect(profileId, honorSwitchRule = false, isRestart = true)
    }

    private fun startWhenAllowed(profileId: String, honorSwitchRule: Boolean) {
        val question = VpnService.prepare(messages.context)
        if (question == null) {
            tunnelStart.start(profileId, honorSwitchRule)
        } else {
            tunnelStart.waitForAnswer(profileId, honorSwitchRule)
            askForVpn(question)
        }
    }

    private fun isActive(state: VpnConnectionState) = state == VpnConnectionState.CONNECTED || state == VpnConnectionState.CONNECTING
}

@Composable
internal fun rememberVpnTunnelActions(viewModel: VpnViewModel, pages: VpnPageStack, pending: PendingVpnStart, messages: VpnMessages): VpnTunnelActions {
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val tunnelStart = VpnTunnelStart(viewModel, pending, messages, notificationPermission)
    val vpnQuestion = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        tunnelStart.onAnswer(isAllowed = result.resultCode == Activity.RESULT_OK)
    }
    return VpnTunnelActions(viewModel, pages, messages, tunnelStart, askForVpn = { vpnQuestion.launch(it) })
}

/** What a server row and its menu do. */
internal fun VpnPanel.serverActions() = VpnServerActions(
    onPick = { server ->
        when {
            // Already on this server: only the choice becomes the user's, the connection stays up
            status.isConnected && status.runtime.activeProfileId == server.id -> save(settings.withPickedServer(server.id), needsReconnect = false)
            // With a tunnel up or starting, connect() checks the server, saves it and moves to it
            status.isTunnelActive -> tunnel.connect(server.id, honorSwitchRule = false, picked = true)
            else -> save(settings.withPickedServer(server.id), needsReconnect = false)
        }
        if (viewModel.uiState.value.settings.switchRule != settings.switchRule) {
            messages.show(messages.text(R.string.vpn_you_choose_now, server.name), FeedbackLevel.INFO)
        }
    },
    onEdit = { open(VpnDialog.EditServer(it)) },
    onShare = { open(VpnDialog.ShareServer(it)) },
    onSync = { server, node ->
        viewModel.syncSingleProfile(server, node) { ok, text -> messages.show(text, if (ok) FeedbackLevel.SUCCESS else FeedbackLevel.ERROR) }
    },
    onSelectRouting = { server, mode ->
        save(
            settings.copy(profiles = settings.profiles.map { if (it.id == server.id) it.copy(routingModeOverride = mode) else it }),
            needsReconnect = mode != server.routingModeOverride && status.runtime.activeProfileId == server.id
        )
    },
    onRemove = { open(VpnDialog.RemoveServer(it)) }
)

/** The ways to add a server, and what is said after them. */
internal class VpnAddServerActions(
    private val viewModel: VpnViewModel,
    private val inputs: VpnAddServerInputs,
    private val dialog: OpenVpnDialog,
    private val messages: VpnMessages,
    /** Ends with the page, and with it the search for a code in a picture. */
    private val scope: CoroutineScope
) {
    fun open() {
        inputs.notice = null
        dialog.open(VpnDialog.AddServer)
    }

    fun close() = dialog.close(VpnDialog.AddServer)

    fun typeLink(text: String) {
        inputs.link = text
        inputs.notice = null
    }

    fun typeSubscription(text: String) {
        inputs.subscription = text
        inputs.notice = null
    }

    fun importLink() {
        val (text, level) = when (val result = viewModel.importLinks(inputs.link)) {
            is LinkImport.Imported -> messages.text(R.string.vpn_imported, result.count) to FeedbackLevel.SUCCESS
            is LinkImport.AlreadySaved -> alreadySavedText(messages.context, viewModel, result.server) to FeedbackLevel.INFO
            LinkImport.NoLink, LinkImport.AllSaved -> {
                inputs.notice = VpnAddNotice(VpnAddField.LINK, messages.text(R.string.vpn_uri_invalid), isError = true)
                return
            }
        }
        inputs.link = ""
        close()
        messages.show(text, level)
    }

    fun importSubscription() {
        inputs.notice = null
        viewModel.importSubscriptionUrl(inputs.subscription) { added, updated, total, error ->
            when {
                error != null -> tellAboutSubscription(error, isError = true)
                updated == 0 && added == 0 -> tellAboutSubscription(messages.text(R.string.vpn_sub_all_saved, total), isError = false)
                else -> {
                    inputs.subscription = ""
                    close()
                    val text = if (updated > 0) messages.text(R.string.vpn_sub_updated, added, updated, total) else messages.text(R.string.vpn_sub_imported, added, total)
                    messages.show(text, FeedbackLevel.SUCCESS)
                }
            }
        }
    }

    /** The import may outlive the sheet. */
    private fun tellAboutSubscription(text: String, isError: Boolean) {
        if (dialog.current == VpnDialog.AddServer) inputs.notice = VpnAddNotice(VpnAddField.SUBSCRIPTION, text, isError)
        else messages.show(text, if (isError) FeedbackLevel.ERROR else FeedbackLevel.INFO)
    }

    fun restoreBuiltIn() {
        close()
        val restored = viewModel.restoreDefaultFleetServers()
        if (restored == 0) messages.show(messages.text(R.string.vpn_restore_none, DEFAULT_FLEET_VPN_PROFILES.size), FeedbackLevel.INFO)
        else messages.show(messages.text(R.string.vpn_restored, restored), FeedbackLevel.SUCCESS)
    }

    /** [onRead] runs once the picture is not needed any more. */
    fun importQrImage(image: Uri, onRead: () -> Unit = {}) {
        scope.launch {
            val code = withContext(Dispatchers.Default) { QrCodeDecoder.decodeFromUri(messages.context, image) }.orEmpty().trim()
            onRead()
            when {
                code.isEmpty() -> messages.show(messages.text(R.string.vpn_qr_none), FeedbackLevel.WARNING)
                code.startsWith("https://", ignoreCase = true) || code.startsWith("http://", ignoreCase = true) -> importScannedSubscription(code)
                else -> importScannedLinks(code)
            }
        }
    }

    private fun importScannedSubscription(url: String) {
        inputs.subscription = url
        viewModel.importSubscriptionUrl(url) { added, updated, total, error ->
            when {
                error != null -> messages.show(error, FeedbackLevel.ERROR)
                updated > 0 -> messages.show(messages.text(R.string.vpn_sub_updated, added, updated, total), FeedbackLevel.SUCCESS)
                else -> messages.show(messages.text(R.string.vpn_qr_sub, added, total), FeedbackLevel.SUCCESS)
            }
        }
    }

    private fun importScannedLinks(text: String) = when (val result = viewModel.importLinks(text)) {
        LinkImport.NoLink -> messages.show(messages.text(R.string.vpn_qr_invalid), FeedbackLevel.WARNING)
        is LinkImport.Imported -> messages.show(messages.text(R.string.vpn_qr_imported, result.count), FeedbackLevel.SUCCESS)
        is LinkImport.AlreadySaved -> messages.show(alreadySavedText(messages.context, viewModel, result.server), FeedbackLevel.INFO)
        LinkImport.AllSaved -> messages.show(messages.text(R.string.vpn_qr_all_saved), FeedbackLevel.INFO)
    }
}

/** Opens the camera or the gallery for the QR code of a server. */
internal class VpnQrScan(val scanWithCamera: () -> Unit, val pickImage: () -> Unit)

/** Belongs to the page and not to the sheet, which is closed when the picture comes. */
@Composable
internal fun rememberVpnQrScan(addServer: VpnAddServerActions, messages: VpnMessages): VpnQrScan {
    val context = messages.context
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { isTaken ->
        val photo = qrPhotoFile(context)
        val uri = if (isTaken && photo.length() > 0L) runCatching { sharedUri(context, photo) }.getOrNull() else null
        if (uri != null) addServer.importQrImage(uri, onRead = { deletePhoto(photo) }) else deletePhoto(photo)
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) addServer.importQrImage(uri)
    }
    return VpnQrScan(
        scanWithCamera = {
            runCatching { camera.launch(sharedUri(context, qrPhotoFile(context))) }.onFailure { error ->
                SafeLog.w("VpnQrScan", "launchCamera", error)
                messages.show(messages.text(R.string.vpn_camera_unavailable), FeedbackLevel.WARNING)
            }
        },
        pickImage = { gallery.launch("image/*") }
    )
}

private fun qrPhotoFile(context: Context): File = File(File(context.cacheDir, "shared").apply { mkdirs() }, "qr_scan_tmp.jpg")

private fun sharedUri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

private fun deletePhoto(photo: File) {
    runCatching { photo.delete() }
}
