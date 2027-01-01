package com.opsdeck.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithText
import com.opsdeck.app.R
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.FleetHealthMonitor
import com.opsdeck.app.model.NodeBenchmarkResult
import com.opsdeck.app.ui.components.AppBottomSheet
import com.opsdeck.app.ui.components.BenchmarkHistorySheet
import com.opsdeck.app.ui.components.ConfirmActionDialog
import com.opsdeck.app.ui.components.HealthAlertsSheet
import com.opsdeck.app.ui.components.TrafficMatrixSheet
import com.opsdeck.app.ui.components.NetworkDiagnosticsSheet
import com.opsdeck.app.ui.components.NodeDetailSheet
import com.opsdeck.app.ui.components.NodePickerSheet
import com.opsdeck.app.ui.components.ProxyConfigDialog
import com.opsdeck.app.ui.components.SftpExplorerSheet
import com.opsdeck.app.ui.components.SslCertificateSheet
import com.opsdeck.app.ui.components.SystemLogsSheet
import com.opsdeck.app.ui.screens.DashboardScreen
import com.opsdeck.app.ui.screens.DashboardState
import com.opsdeck.app.ui.screens.DnsScreen
import com.opsdeck.app.ui.screens.FleetScreen
import com.opsdeck.app.ui.screens.MetricsScreen
import com.opsdeck.app.ui.screens.QuickMaintenanceScreen
import com.opsdeck.app.ui.screens.SecurityLockScreen
import com.opsdeck.app.ui.screens.ServicesScreen
import com.opsdeck.app.ui.screens.ToolsScreen
import com.opsdeck.app.ui.screens.ToolsSegment
import com.opsdeck.app.ui.screens.VpnScreen
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
import com.opsdeck.app.vpn.VpnRuntimeSnapshot
import com.opsdeck.app.vpn.VpnHealth
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnProfile
import com.opsdeck.app.vpn.ConnectionLog
import com.opsdeck.app.vpn.RouteLane
import com.opsdeck.app.vpn.VpnSettings
import com.opsdeck.app.vpn.routeTraffic
import com.opsdeck.app.vpn.withPlace
import com.opsdeck.app.vpn.withRoute
import com.opsdeck.app.vpn.withRoutedSite
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders screens with [SampleFleetData] to PNG for UI review. Excluded from normal test runs;
 * enable with -PrenderScreens=<label>. Nothing here touches the network or real credentials.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class ScreenRenderTest {

    companion object {
        private const val TALL = "w400dp-h3000dp-xhdpi"

        /**
         * Safety interlock: some screens open SSH sessions on launch. Refuse to render unless outbound connections are
         * blocked (the Gradle render task points sockets at a dead local proxy).
         */
        @JvmStatic
        @BeforeClass
        fun requireNetworkBlackhole() {
            val reachable = try {
                Socket().use { it.connect(InetSocketAddress("1.1.1.1", 443), 2_000) }
                true
            } catch (_: Exception) {
                false
            }
            check(!reachable) { "Outbound network is reachable; refusing to render screens that open SSH sessions" }
        }
    }

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val nodes = SampleFleetData.nodes()
    private val alerts = FleetHealthMonitor.generateAlerts(nodes)

    private fun render(name: String, mode: ThemeMode, interact: () -> Unit = {}, content: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            OpsDeckTheme(themeMode = mode) {
                Surface(color = AppColors.background, modifier = Modifier.fillMaxSize()) { content() }
            }
        }
        composeRule.mainClock.advanceTimeBy(1_500)
        interact()
        // The clock is manual: publish state written by the interaction, then let it recompose and lay out
        Snapshot.sendApplyNotifications()
        repeat(3) {
            composeRule.mainClock.advanceTimeBy(500)
            composeRule.waitForIdle()
        }
        val root = composeRule.activity.window.decorView.rootView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Sheets and dialogs live in their own windows: composite every root view in z-order
        allRootViews().ifEmpty { listOf(root) }.forEach { view ->
            if (view.width == 0 || view.height == 0) return@forEach
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            canvas.save()
            canvas.translate(location[0].toFloat(), location[1].toFloat())
            view.draw(canvas)
            canvas.restore()
        }
        val dir = File(System.getProperty("screens.outDir"), System.getProperty("screens.label") ?: "latest")
        dir.mkdirs()
        val suffix = if (mode == ThemeMode.LIGHT) "light" else "dark"
        File(dir, "${name}_$suffix.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun allRootViews(): List<View> = try {
        val globalClass = Class.forName("android.view.WindowManagerGlobal")
        val global = globalClass.getMethod("getInstance").invoke(null)
        val viewsField = globalClass.getDeclaredField("mViews").apply { isAccessible = true }
        (viewsField.get(global) as List<View>).toList()
    } catch (_: Exception) {
        emptyList()
    }

    // Mirrors MainScreen's shell: bottom bar on phones, side rail on wide windows
    @Composable
    private fun WithChrome(tab: NavTab, content: @Composable () -> Unit) {
        val rail = useNavigationRail()
        Scaffold(
            topBar = {
                AppTopBar(
                    title = tab.title,
                    subtitle = "9/10 online · ${alerts.size} alerts",
                    isRefreshing = false,
                    alertCount = alerts.size,
                    onRefresh = {},
                    onOpenAlerts = {},
                    onOpenSettings = {}
                )
            },
            bottomBar = { if (!rail) AppBottomBar(currentTab = tab, hasCriticalAlerts = true, onTabSelected = {}) },
            containerColor = AppColors.background
        ) { padding ->
            Row(modifier = Modifier.padding(padding)) {
                if (rail) AppNavigationRail(currentTab = tab, hasCriticalAlerts = true, onTabSelected = {})
                Surface(color = AppColors.background, modifier = Modifier.weight(1f)) { content() }
            }
        }
    }

    @Composable
    private fun Dashboard() {
        DashboardScreen(
            state = DashboardState(
                nodes = nodes,
                alerts = alerts,
                aiStatus = SampleFleetData.aiStatus(),
                sslCerts = SampleFleetData.sslCerts(),
                fleetSeries = SampleFleetData.fleetSeries(),
                nodeBeats = SampleFleetData.nodeBeats(nodes),
                phone = SampleFleetData.phone(),
                routingMode = "dual",
                isRefreshing = false,
                lastRefreshMs = System.currentTimeMillis() - 12_000
            ),
            onRefresh = {}, onOpenAlerts = {}, onOpenNode = {}, onOpenNodes = {}, onOpenServices = {},
            onOpenSsl = {}, onOpenDns = {}, onAction = {}, onOpenTerminal = {}
        )
    }

    @Composable
    private fun Nodes() {
        FleetScreen(nodes = nodes, onNodeSelect = {}, onCopyIp = {}, onAddHost = {}, nodeBeats = SampleFleetData.nodeBeats(nodes), onOpenTerminal = {})
    }

    @Composable
    private fun Services() {
        ServicesScreen(nodes = nodes, aiGatewayStatus = SampleFleetData.aiStatus(), sslCerts = SampleFleetData.sslCerts())
    }

    @Composable
    private fun Tools(segment: ToolsSegment) {
        ToolsScreen(
            segment = segment,
            onSegmentChange = {},
            maintenanceContent = { QuickMaintenanceScreen(nodes = nodes) },
            performanceContent = {
                MetricsScreen(
                    nodes = nodes,
                    isBenchmarking = false,
                    testingHostName = "",
                    benchmarkPhase = "",
                    benchmarkVersion = 1,
                    liveSpeedMbps = { 0f },
                    liveSpeedResults = androidx.compose.runtime.remember {
                        mutableStateMapOf(
                            "alpha" to NodeBenchmarkResult(412.0, 388.5, emptyList()),
                            "golf" to NodeBenchmarkResult(96.2, 120.4, emptyList())
                        )
                    },
                    livePingMap = androidx.compose.runtime.remember { mutableStateMapOf() }
                )
            }
        )
    }

    @Test fun dashboardDark() = render("dashboard", ThemeMode.DARK) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }
    @Test @Config(qualifiers = TALL) fun dashboardTall() = render("dashboard_full", ThemeMode.DARK) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }
    @Test @Config(qualifiers = TALL) fun dashboardTallLight() = render("dashboard_full", ThemeMode.LIGHT) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }
    @Test fun dashboardLight() = render("dashboard", ThemeMode.LIGHT) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }
    @Test fun nodesDark() = render("nodes", ThemeMode.DARK) { WithChrome(NavTab.NODES) { Nodes() } }
    @Test fun nodesLight() = render("nodes", ThemeMode.LIGHT) { WithChrome(NavTab.NODES) { Nodes() } }
    @Test fun servicesDark() = render("services", ThemeMode.DARK) { WithChrome(NavTab.SERVICES) { Services() } }
    @Test fun servicesLight() = render("services", ThemeMode.LIGHT) { WithChrome(NavTab.SERVICES) { Services() } }
    @Test @Config(qualifiers = TALL) fun servicesTall() = render("services_full", ThemeMode.DARK) { WithChrome(NavTab.SERVICES) { Services() } }
    @Test @Config(qualifiers = TALL) fun toolsTall() = render("tools_full", ThemeMode.DARK) { WithChrome(NavTab.TOOLS) { Tools(ToolsSegment.MAINTENANCE) } }
    @Test @Config(qualifiers = TALL) fun speedTall() = render("speed_full", ThemeMode.DARK) { WithChrome(NavTab.TOOLS) { Tools(ToolsSegment.PERFORMANCE) } }
    @Test fun toolsResult() = render("tools_result", ThemeMode.LIGHT) {
        androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
            com.opsdeck.app.ui.screens.TaskResultCard("Load", "$ uptime\n 10:12:01 up 5 days, load average: 0.16, 0.10, 0.09", true, null, {}, {}, {})
            com.opsdeck.app.ui.screens.TaskResultCard("Restart Xray", "$ systemctl restart xray\nERROR: Unit xray.service not found", false, false, {}, {}, {})
        }
    }
    @Test fun toolsLargeFont() { org.robolectric.RuntimeEnvironment.setFontScale(1.5f); render("tools_font150", ThemeMode.DARK) { WithChrome(NavTab.TOOLS) { Tools(ToolsSegment.PERFORMANCE) } } }
    @Test fun servicesLargeFont() { org.robolectric.RuntimeEnvironment.setFontScale(1.5f); render("services_font150", ThemeMode.DARK) { WithChrome(NavTab.SERVICES) { Services() } } }
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h860dp-xhdpi") fun vpnRepairChinese() = render("vpn_repair_zh", ThemeMode.DARK) {
        com.opsdeck.app.ui.vpn.VpnRecoverySheet("JP · Tokyo", "https://example.com", {}, {}, {}, {})
    }
    @Test fun vpnRepairLight() = render("vpn_repair", ThemeMode.LIGHT) {
        com.opsdeck.app.ui.vpn.VpnRecoverySheet("JP · Tokyo", "https://example.com", {}, {}, {}, {})
    }
    @Test fun terminalLight() = render("terminal", ThemeMode.LIGHT) {
        WithChrome(NavTab.TOOLS) { com.opsdeck.app.ui.screens.ActionsScreen(nodes = nodes, onCopyText = {}) }
    }
    @Test fun toolsDark() = render("tools", ThemeMode.DARK) { WithChrome(NavTab.TOOLS) { Tools(ToolsSegment.MAINTENANCE) } }
    @Test fun speedDark() = render("speed", ThemeMode.DARK) { WithChrome(NavTab.TOOLS) { Tools(ToolsSegment.PERFORMANCE) } }
    @Test fun lockDark() = render("lock", ThemeMode.DARK) { SecurityLockScreen(correctPin = "1234", onUnlockSuccess = {}) }
    @Test fun lockLight() = render("lock", ThemeMode.LIGHT) { SecurityLockScreen(correctPin = "1234", onUnlockSuccess = {}) }

    @Test fun speedLight() = render("speed", ThemeMode.LIGHT) { WithChrome(NavTab.TOOLS) { Tools(ToolsSegment.PERFORMANCE) } }

    private fun hero(adBlockOnly: Boolean): @Composable () -> Unit = {
        WithChrome(NavTab.VPN) {
            com.opsdeck.app.ui.vpn.VpnHeroPowerCard(
                settings = com.opsdeck.app.vpn.VpnSettings(
                    profiles = listOf(com.opsdeck.app.vpn.VpnProfile(id = "p1", name = "Primary", vlessUri = "")),
                    activeProfileId = "p1",
                    adBlockOnlyMode = adBlockOnly
                ),
                onToggleConnect = {}
            )
        }
    }
    @Test fun vpnHeroDark() = render("vpn_hero", ThemeMode.DARK, content = hero(adBlockOnly = false))
    @Test fun vpnHeroAdsOnlyDark() = render("vpn_hero_ads_only", ThemeMode.DARK, content = hero(adBlockOnly = true))

    @Test fun terminalKeysDark() = render("terminal_keys", ThemeMode.DARK) {
        com.opsdeck.app.ui.terminal.TerminalAccessoryAndCommandBar(true, true, "", {}, {}, {})
    }
    @Test fun settingsBackupDark() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        render("settings_backup", ThemeMode.DARK) {
            com.opsdeck.app.ui.screens.ConfigScreen(initialSection = com.opsdeck.app.ui.screens.CONFIG_SECTION_BACKUP)
        }
    }

    @Test fun settingsDark() = renderSettings(ThemeMode.DARK)
    @Test fun settingsLight() = renderSettings(ThemeMode.LIGHT)

    @Test @Config(qualifiers = TALL) fun settingsBackgroundDark() = renderSettingsPage("background", "In the background")
    @Test @Config(qualifiers = TALL) fun settingsLockDark() = renderSettingsPage("lock", "App lock")
    @Test @Config(qualifiers = TALL) fun settingsConnectionDark() = renderSettingsPage("connection", "Connection")
    @Test @Config(qualifiers = TALL) fun settingsSshDark() = renderSettingsPage("ssh", "SSH sign-in")
    @Test @Config(qualifiers = TALL) fun settingsCloudDark() = renderSettingsPage("cloud", "Oracle and Google Cloud")
    @Test @Config(qualifiers = TALL) fun settingsTailscaleDark() = renderSettingsPage("tailscale", "Tailscale")
    @Test @Config(qualifiers = TALL) fun settingsCloudflareDark() = renderSettingsPage("cloudflare", "Cloudflare DNS")
    @Test @Config(qualifiers = TALL) fun settingsLogDark() = renderSettingsPage("log", "App log")
    @Test fun settingsLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        render("settings_font150", ThemeMode.DARK) { com.opsdeck.app.ui.screens.ConfigScreen(themeMode = ThemeMode.DARK) }
    }
    @Test fun alertsLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        render("sheet_alerts_font150", ThemeMode.DARK) {
            OverDashboard { HealthAlertsSheet(healthScore = 10, alerts = alerts, onDismiss = {}, onDismissAlert = {}, onClearAllAlerts = {}) }
        }
    }

    private fun renderSettingsPage(name: String, row: String) {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        render("settings_$name", ThemeMode.DARK, interact = { clickText(row) }) { com.opsdeck.app.ui.screens.ConfigScreen(isLockEnabled = true, themeMode = ThemeMode.DARK) }
    }

    private fun renderSettings(mode: ThemeMode) {
        // ConfigScreen observes WorkManager, which needs an explicit test initialisation under Robolectric
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(composeRule.activity.applicationContext)
        render("settings", mode) { com.opsdeck.app.ui.screens.ConfigScreen(themeMode = mode) }
    }

    @Composable
    private fun OverDashboard(sheet: @Composable () -> Unit) {
        WithChrome(NavTab.DASHBOARD) { Dashboard() }
        sheet()
    }

    // Connects on open; the render task routes sockets to a dead local proxy, so this shows the offline state
    @Test fun terminalDark() = render("terminal", ThemeMode.DARK) {
        WithChrome(NavTab.TOOLS) { com.opsdeck.app.ui.screens.ActionsScreen(nodes = nodes, onCopyText = {}) }
    }

    @Test fun alertsDark() = render("sheet_alerts", ThemeMode.DARK) {
        OverDashboard { HealthAlertsSheet(healthScore = 10, alerts = alerts, onDismiss = {}, onDismissAlert = {}, onClearAllAlerts = {}) }
    }
    @Test fun alertsLight() = render("sheet_alerts", ThemeMode.LIGHT) {
        OverDashboard { HealthAlertsSheet(healthScore = 10, alerts = alerts, onDismiss = {}, onDismissAlert = {}, onClearAllAlerts = {}) }
    }
    @Test fun sslDark() = render("sheet_ssl", ThemeMode.DARK) {
        OverDashboard { SslCertificateSheet(sslCerts = SampleFleetData.sslCerts(), onDismiss = {}) }
    }
    @Test fun dnsLight() = render("sheet_dns", ThemeMode.LIGHT) {
        OverDashboard { AppBottomSheet(onDismiss = {}) { DnsScreen(nodes = nodes, onVerifyDns = {}, onClose = {}) } }
    }
    @Test @Config(qualifiers = TALL) fun nodeDetailTall() = render("sheet_node_full", ThemeMode.DARK) {
        OverDashboard {
            NodeDetailSheet(node = nodes.first { it.hostname == "charlie" }, history = SampleFleetData.nodeHistory(), onDismiss = {}, onCopyText = {}, onOpenSshTerminal = {})
        }
    }
    @Test fun nodesLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        render("nodes_font150", ThemeMode.DARK) { WithChrome(NavTab.NODES) { Nodes() } }
    }
    @Test fun nodeDetailDark() = render("sheet_node", ThemeMode.DARK) {
        OverDashboard {
            NodeDetailSheet(node = nodes.first { it.hostname == "delta" }, history = SampleFleetData.nodeHistory(), onDismiss = {}, onCopyText = {}, onOpenSshTerminal = {})
        }
    }
    @Test fun nodeDetailLight() = render("sheet_node", ThemeMode.LIGHT) {
        OverDashboard {
            NodeDetailSheet(node = nodes.first { it.hostname == "delta" }, history = SampleFleetData.nodeHistory(), onDismiss = {}, onCopyText = {}, onOpenSshTerminal = {})
        }
    }
    @Test fun pickerDark() = render("sheet_picker", ThemeMode.DARK) {
        OverDashboard { NodePickerSheet(title = "Open SSH terminal", subtitle = "Choose a node", nodes = nodes, onPick = {}, onDismiss = {}) }
    }
    // These open SSH sessions on launch, so they render their offline / error state (sockets go to a dead proxy)
    @Test fun sftpDark() = render("sheet_sftp", ThemeMode.DARK) { OverDashboard { SftpExplorerSheet(node = node("charlie"), onDismiss = {}) } }
    @Test fun proxyDark() = render("dialog_proxy", ThemeMode.DARK) { OverDashboard { ProxyConfigDialog(node = node("golf"), onDismiss = {}, onCopyText = {}) } }
    @Test fun trafficDark() = render("sheet_traffic", ThemeMode.DARK) { OverDashboard { TrafficMatrixSheet(nodes = nodes, onDismiss = {}) } }
    @Test fun systemLogsDark() = render("sheet_logs", ThemeMode.DARK) { OverDashboard { SystemLogsSheet(node = node("charlie"), onDismiss = {}) } }

    // autoRun = false: the route probe runs the system ping, which the socket proxy can't block
    @Test fun diagnosticsDark() = render("sheet_diagnostics", ThemeMode.DARK) {
        OverDashboard { NetworkDiagnosticsSheet(initialNode = node("charlie"), onDismiss = {}, autoRun = false) }
    }
    @Test fun diagnosticsLight() = render("sheet_diagnostics", ThemeMode.LIGHT) {
        OverDashboard { NetworkDiagnosticsSheet(initialNode = node("charlie"), onDismiss = {}, autoRun = false) }
    }
    @Test fun speedHistoryDark() = render("sheet_speed_history", ThemeMode.DARK) {
        OverDashboard { BenchmarkHistorySheet(node = node("alpha"), history = SampleFleetData.benchmarkHistory(), onDismiss = {}) }
    }
    @Test fun speedHistoryLight() = render("sheet_speed_history", ThemeMode.LIGHT) {
        OverDashboard { BenchmarkHistorySheet(node = node("alpha"), history = SampleFleetData.benchmarkHistory(), onDismiss = {}) }
    }

    private fun node(hostname: String) = nodes.first { it.hostname == hostname }

    @Test fun confirmLight() = render("dialog_confirm", ThemeMode.LIGHT) {
        OverDashboard {
            ConfirmActionDialog(
                title = "Reboot delta?",
                message = "Active SSH and proxy sessions on delta will drop until it comes back online.",
                confirmLabel = "Reboot",
                onConfirm = {},
                onDismiss = {}
            )
        }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun lockLandscape() = render("lock_landscape", ThemeMode.DARK) { SecurityLockScreen(correctPin = "1234", onUnlockSuccess = {}) }

    @Test
    @Config(qualifiers = "w900dp-h1200dp-mdpi")
    fun dashboardTablet() = render("dashboard_tablet", ThemeMode.LIGHT) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xhdpi")
    fun dashboardLandscape() = render("dashboard_landscape", ThemeMode.DARK) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }

    // The full VPN tab, on a window tall enough to show each section without scrolling
    private fun renderVpn(
        name: String,
        mode: ThemeMode,
        page: Int? = null,
        session: VpnRuntimeSnapshot? = null,
        adBlockOnly: Boolean = false,
        rule: com.opsdeck.app.vpn.VpnServerSwitchRule = com.opsdeck.app.vpn.VpnServerSwitchRule.MANUAL_FAILOVER,
        apps: com.opsdeck.app.vpn.PerAppProxyMode = com.opsdeck.app.vpn.PerAppProxyMode.ALL_APPS,
        routes: List<com.opsdeck.app.vpn.TrafficRoute>? = null,
        place: com.opsdeck.app.vpn.VpnPlace? = null,
        network: String = "",
        /** Replaces the usual servers and settings. */
        own: VpnSettings? = null,
        interact: () -> Unit = {}
    ) {
        OpsDeckVpnService.resetStateForTests()
        session?.let(::fakeVpnSession)
        val context = composeRule.activity.applicationContext
        installApps(
            context, "com.anthropic.claude" to "Claude", "com.openai.chatgpt" to "ChatGPT", "com.google.android.gm" to "Gmail",
            "com.android.chrome" to "Chrome", "org.telegram.messenger" to "Telegram", "com.spotify.music" to "Spotify",
            "com.tencent.mm" to "WeChat", "com.eg.android.AlipayGphone" to "Alipay", "com.example.notes" to "Field notes"
        )
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
        org.robolectric.Shadows.shadowOf(context.getSystemService(android.telephony.TelephonyManager::class.java)).setNetworkCountryIso(network)
        val now = System.currentTimeMillis()
        val profiles = listOf(
            Triple("Tokyo WS", "JP", 48L), Triple("Singapore gRPC backup", "SG", 212L), Triple("Frankfurt", "DE", -2L), Triple("Home relay", "", 0L)
        ).mapIndexed { i, (label, country, delay) ->
            VpnProfile(
                id = "p$i", name = label, countryCode = country, lastRealDelayMs = delay, lastDelayCheckedAtMs = if (delay == 0L) 0L else now - 300_000L,
                vlessUri = if (country.isEmpty()) "" else "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws&host=node-$i.example.net&path=/x"
            )
        }
        AppContainer.get(context).securityPreferences.saveVpnSettings(
            VpnSettings(
                trafficRoutesEnabled = routes != null, trafficRoutes = routes,
                profiles = profiles, activeProfileId = "p0", adBlockOnlyMode = adBlockOnly, switchRule = rule, preferredCountryCode = "JP",
                perAppMode = apps, selectedAppPackages = listOf("com.anthropic.claude", "com.google.android.gm", "com.android.chrome"),
                customPerAppPresets = if (apps == com.opsdeck.app.vpn.PerAppProxyMode.ALL_APPS) emptyList() else listOf(
                    com.opsdeck.app.vpn.CustomPerAppPreset("c1", "Work phone", com.opsdeck.app.vpn.PerAppProxyMode.ONLY_SELECTED, listOf("com.android.chrome", "com.google.android.gm"))
                ),
                customBlockedDomains = listOf("ads.example.com"), customAllowedDomains = listOf("shop.example.com")
            ).let { own ?: if (place == null) it else it.withPlace(place) }
        )
        render(name, mode, interact = {
            page?.let { clickText(composeRule.activity.getString(it)) }
            interact()
        }) {
            WithChrome(NavTab.VPN) { VpnScreen(nodes = nodes) }
        }
    }

    /** The bottom bar can repeat a label, so take the first one that can be clicked. */
    private fun clickText(text: String) {
        composeRule.onAllNodes(hasText(text) and androidx.compose.ui.test.hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(500)
    }

    @Test fun vpnDark() = renderVpn("vpn_home", ThemeMode.DARK)
    @Test fun vpnLight() = renderVpn("vpn_home", ThemeMode.LIGHT)
    @Test fun vpnPlaceAbroad() = renderVpn("vpn_place_abroad", ThemeMode.DARK, place = com.opsdeck.app.vpn.VpnPlace.ABROAD)
    @Test fun vpnPlaceHongKong() = renderVpn("vpn_place_hk", ThemeMode.DARK, place = com.opsdeck.app.vpn.VpnPlace.HONG_KONG)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h860dp-xhdpi")
    fun vpnPlaceOfferChinese() = renderVpn("vpn_place_offer_zh", ThemeMode.DARK, place = com.opsdeck.app.vpn.VpnPlace.ABROAD, network = "cn")
    @Test @Config(qualifiers = "w400dp-h2000dp-xhdpi")
    fun vpnRoutesHongKong() = renderVpn("vpn_routes_hk", ThemeMode.LIGHT, R.string.vpn_page_routes, place = com.opsdeck.app.vpn.VpnPlace.HONG_KONG)
    private val threeRoutes = listOf(
        com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.AI, "JP", sites = listOf("ai.example.com")),
        com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.HONG_KONG, "HK", addedApps = listOf("com.example.notes")),
        com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.CHINA, com.opsdeck.app.vpn.TrafficRoute.DIRECT)
    )

    @Test fun vpnHomeRoutes() = renderVpn("vpn_home_routes", ThemeMode.DARK, routes = threeRoutes)
    private val oneServerDown = VpnRuntimeSnapshot(
        state = VpnConnectionState.CONNECTED, health = VpnHealth.OK, activeProfileId = "p1", activeProfileName = "Singapore gRPC backup",
        standIns = listOf(
            com.opsdeck.app.vpn.RouteStandIn(com.opsdeck.app.vpn.TrafficKind.AI, "JP", "SG"),
            com.opsdeck.app.vpn.RouteStandIn(com.opsdeck.app.vpn.TrafficKind.HONG_KONG, "HK", com.opsdeck.app.vpn.TrafficRoute.MAIN_SERVER)
        )
    )
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1300dp-xhdpi") fun vpnHomeStandInChinese() =
        renderVpn("vpn_home_stand_in_zh", ThemeMode.DARK, session = oneServerDown, routes = threeRoutes)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1300dp-xhdpi") fun vpnRoutesStandInChinese() =
        renderVpn("vpn_routes_stand_in_zh", ThemeMode.DARK, R.string.vpn_page_routes, session = oneServerDown, routes = threeRoutes)
    @Test @Config(qualifiers = TALL) fun vpnRoutesStandIn() =
        renderVpn("vpn_routes_stand_in", ThemeMode.LIGHT, R.string.vpn_page_routes, session = oneServerDown, routes = threeRoutes)
    @Test @Config(qualifiers = TALL) fun vpnRoutes() = renderVpn("vpn_routes", ThemeMode.DARK, R.string.vpn_page_routes, routes = threeRoutes)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1300dp-xhdpi") fun vpnRoutesChinese() =
        renderVpn("vpn_routes_zh", ThemeMode.LIGHT, R.string.vpn_page_routes, apps = com.opsdeck.app.vpn.PerAppProxyMode.BYPASS_SELECTED, routes = threeRoutes)
    @Test @Config(qualifiers = TALL) fun vpnRouteEdit() =
        renderVpn("vpn_route_edit", ThemeMode.DARK, R.string.vpn_page_routes, routes = threeRoutes) { clickText(composeRule.activity.getString(R.string.vpn_route_ai_hint)) }
    /** AI through the United States, everything else without VPN, and a main server in Japan that is only a backup. */
    private val onlyAi = VpnSettings(
        trafficRoutesEnabled = true, trafficRoutes = listOf(com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.AI, "US")), restDirect = true,
        profiles = listOf("Japan" to "JP", "United States" to "US", "South Korea" to "KR", "Hong Kong" to "HK").mapIndexed { i, (label, country) ->
            VpnProfile(
                id = "p$i", name = "$label 1", countryCode = country, lastRealDelayMs = 60L + 40L * i, lastDelayCheckedAtMs = System.currentTimeMillis() - 300_000L,
                vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws&host=node-$i.example.net&path=/x"
            )
        },
        activeProfileId = "p0"
    )
    private val onlyAiSession get() = session(VpnConnectionState.CONNECTED, VpnHealth.OK)
        .copy(activeProfileName = "Japan 1", vpnOnlyFor = listOf(com.opsdeck.app.vpn.TrafficKind.AI), isMainServerIdle = true)

    private fun renderOnlyAi(name: String, page: Int? = null) {
        com.opsdeck.app.vpn.XrayCoreBridge.coreAvailableOverride = { true }
        try {
            renderVpn(name, ThemeMode.DARK, page, onlyAiSession, own = onlyAi)
        } finally {
            com.opsdeck.app.vpn.XrayCoreBridge.coreAvailableOverride = null
        }
    }
    @Test @Config(qualifiers = "w400dp-h1100dp-xhdpi") fun onlyAiHome() = renderOnlyAi("only_ai_home")
    @Test @Config(qualifiers = "w400dp-h1700dp-xhdpi") fun onlyAiRoutes() = renderOnlyAi("only_ai_routes", R.string.vpn_page_routes)
    @Test @Config(qualifiers = "w400dp-h1100dp-xhdpi") fun onlyAiServer() = renderOnlyAi("only_ai_server", R.string.vpn_page_server)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1100dp-xhdpi") fun onlyAiHomeChinese() = renderOnlyAi("only_ai_home_zh")
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1700dp-xhdpi") fun onlyAiRoutesChinese() = renderOnlyAi("only_ai_routes_zh", R.string.vpn_page_routes)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1100dp-xhdpi") fun onlyAiServerChinese() = renderOnlyAi("only_ai_server_zh", R.string.vpn_page_server)

    /** In the mainland: AI and everything else both use Osaka, and each has its own speed. */
    private val mainland = VpnSettings(
        profiles = listOf("\uD83C\uDDEF\uD83C\uDDF5 JP Osaka" to "JP", "\uD83C\uDDED\uD83C\uDDF0 HK Kowloon" to "HK").mapIndexed { i, (label, country) ->
            VpnProfile(
                id = "p$i", name = label, countryCode = country, lastRealDelayMs = 320L - 200L * i, lastDelayCheckedAtMs = System.currentTimeMillis() - 300_000L,
                vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws&host=node-$i.example.net&path=/x"
            )
        },
        activeProfileId = "p0", adBlockLastUpdatedMs = System.currentTimeMillis() - 3_600_000L
    ).withPlace(com.opsdeck.app.vpn.VpnPlace.MAINLAND)
    private val mainlandSession get() = session(VpnConnectionState.CONNECTED, VpnHealth.OK).copy(
        activeProfileName = mainland.profiles[0].name, lastDelayMs = 320L, connectedSinceMs = System.currentTimeMillis() - 1_500_000L,
        proxyRxBytesPerSec = 25_600L, proxyTxBytesPerSec = 1_140L, proxyTotalRxBytes = 41_000_000L, proxyTotalTxBytes = 2_100_000L,
        directRxBytesPerSec = 310_000L, directTxBytesPerSec = 9_030L, directTotalRxBytes = 96_000_000L, directTotalTxBytes = 4_000_000L
    ).withRouteSpeeds()

    private fun VpnRuntimeSnapshot.withRouteSpeeds() = copy(routeTraffic = mainland.routeTraffic().map { route ->
        fun speed(rx: Long, tx: Long, total: Long) = route.copy(rxBytesPerSec = rx, txBytesPerSec = tx, totalBytes = total)
        when (route.lane) {
            RouteLane.AI -> speed(18_400L, 640L, 12_400_000L)
            RouteLane.HONG_KONG -> speed(0L, 0L, 2_300_000L)
            RouteLane.CHINA -> speed(305_000L, 8_200L, 95_000_000L)
            RouteLane.SERVER -> speed(7_200L, 500L, 28_400_000L)
            RouteLane.DIRECT -> speed(5_000L, 830L, 5_000_000L)
        }
    })

    private fun renderMainland(name: String, page: Int? = null, mode: ThemeMode = ThemeMode.DARK, interact: () -> Unit = {}) {
        com.opsdeck.app.vpn.XrayCoreBridge.coreAvailableOverride = { true }
        fillConnectionLog()
        // As with a running core
        val logPath = com.opsdeck.app.vpn.BlockedSiteLog::class.java.getDeclaredField("sessionPath").apply { isAccessible = true }
        logPath.set(null, "x")
        try {
            renderVpn(name, mode, page, mainlandSession, own = mainland, interact = interact)
        } finally {
            com.opsdeck.app.vpn.XrayCoreBridge.coreAvailableOverride = null
            ConnectionLog.resetForTests()
            logPath.set(null, null)
        }
    }

    private fun fillConnectionLog() {
        val apps = listOf("com.tencent.mm", "com.openai.chatgpt", "com.android.chrome", "org.telegram.messenger")
        ConnectionLog.setOn(composeRule.activity.applicationContext, true)
        ConnectionLog.beginForTests(app = { _, _, port, _, _ -> apps[port - 1] }, server = { mainland.profiles[if (it == "proxy") 0 else 1].name })
        val now = System.currentTimeMillis()
        fun line(id: Int, text: String, agoMs: Long) = ConnectionLog.onLine("2027/01/01 22:03:11.443089 [Info] [$id] $text", now - agoMs)
        fun connection(id: Int, app: Int, target: String, name: String, outbound: String, agoMs: Long, network: String = "tcp") {
            line(id, "proxy/tun: processing from $network:172.19.0.1:$app to $network:$target", agoMs)
            line(id, "app/dispatcher: sniffed domain: $name", agoMs)
            line(id, "app/dispatcher: taking detour [$outbound] for [$network:$name:443]", agoMs)
        }
        connection(1, 3, "192.0.2.44:443", "news.example.com", "proxy", 52_000L)
        connection(2, 1, "198.51.100.20:80", "video.example.cn", "route-cn.direct", 41_000L)
        line(2, "proxy/freedom: failed to open connection to tcp:video.example.cn:80 > dial tcp 198.51.100.20:80: i/o timeout", 25_000L)
        connection(3, 2, "192.0.2.10:443", "chat.example.ai", "route-ai.proxy", 21_000L)
        connection(4, 3, "192.0.2.81:443", "shop.example.hk", "route-hk.${com.opsdeck.app.vpn.TrafficRouteTags.serverTag("p1")}", 9_000L)
        connection(5, 1, "198.51.100.8:443", "chat.example.cn", "route-cn.direct", 4_000L)
        line(5, "proxy/freedom: connection opened to tcp:chat.example.cn:443, local endpoint 10.0.0.2:1, remote endpoint 198.51.100.8:443", 3_962L)
        connection(6, 4, "192.0.2.90:443", "telegram.example.org", "proxy", 2_000L)
    }

    @Test @Config(qualifiers = "w400dp-h1000dp-xhdpi") fun routeSpeeds() = renderMainland("route_speeds")
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1000dp-xhdpi") fun routeSpeedsChinese() = renderMainland("route_speeds_zh")
    @Test @Config(qualifiers = "w400dp-h1000dp-xhdpi") fun routeSpeedsLight() = renderMainland("route_speeds", mode = ThemeMode.LIGHT)
    @Test @Config(qualifiers = "w360dp-h1100dp-xhdpi") fun routeSpeedsLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        renderMainland("route_speeds_font130")
    }
    @Test @Config(qualifiers = "w400dp-h1700dp-xhdpi") fun routeSpeedsWholePage() = renderMainland("route_speeds_page")
    @Test @Config(qualifiers = "w400dp-h1150dp-xhdpi") fun connectionLog() = renderMainland("connection_log", R.string.vpn_log_title)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun connectionLogChinese() = renderMainland("connection_log_zh", R.string.vpn_log_title)

    /** Servers in four countries, the main one in Japan. Everything follows from the place. */
    private fun automatic(place: com.opsdeck.app.vpn.VpnPlace) = VpnSettings(
        profiles = listOf("JP Osaka" to "JP", "US Los Angeles" to "US", "KR Seoul" to "KR", "HK Kowloon" to "HK").mapIndexed { i, (label, country) ->
            VpnProfile(
                id = "p$i", name = label, countryCode = country, lastRealDelayMs = 60L + 40L * i, lastDelayCheckedAtMs = System.currentTimeMillis() - 300_000L,
                vlessUri = "vless://11111111-2222-3333-4444-555555555555@node-$i.example.net:443?security=tls&type=ws&host=node-$i.example.net&path=/x"
            )
        },
        activeProfileId = "p0"
    ).withPlace(place)
    private fun renderAutomatic(name: String, place: com.opsdeck.app.vpn.VpnPlace, page: Int? = null, mode: ThemeMode = ThemeMode.DARK, change: (VpnSettings) -> VpnSettings = { it }, interact: () -> Unit = {}) =
        renderVpn(name, mode, page, own = change(automatic(place)), interact = interact)
    private val aiThroughKorea = { it: VpnSettings -> it.withRoute(com.opsdeck.app.vpn.TrafficRoute(com.opsdeck.app.vpn.TrafficKind.AI, "KR")) }

    @Test @Config(qualifiers = "w400dp-h1150dp-xhdpi") fun autoMainland() = renderAutomatic("auto_mainland", com.opsdeck.app.vpn.VpnPlace.MAINLAND)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun autoMainlandChinese() = renderAutomatic("auto_mainland_zh", com.opsdeck.app.vpn.VpnPlace.MAINLAND)
    @Test @Config(qualifiers = "w400dp-h1150dp-xhdpi") fun autoAbroad() = renderAutomatic("auto_abroad", com.opsdeck.app.vpn.VpnPlace.ABROAD)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun autoAbroadChinese() = renderAutomatic("auto_abroad_zh", com.opsdeck.app.vpn.VpnPlace.ABROAD)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun autoChangedChinese() =
        renderAutomatic("auto_changed_zh", com.opsdeck.app.vpn.VpnPlace.MAINLAND, change = aiThroughKorea)
    @Test @Config(qualifiers = "w400dp-h1150dp-xhdpi") fun manualPage() = renderAutomatic("manual", com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun manualPageChinese() = renderAutomatic("manual_zh", com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes)
    @Test @Config(qualifiers = "w400dp-h1150dp-xhdpi") fun manualPageLight() =
        renderAutomatic("manual", com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes, ThemeMode.LIGHT)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun manualChangedChinese() =
        renderAutomatic("manual_changed_zh", com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes, change = aiThroughKorea)
    @Test @Config(qualifiers = "w360dp-h1400dp-xhdpi") fun manualPageLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        renderAutomatic("manual_font130", com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes, change = aiThroughKorea)
    }
    @Test @Config(qualifiers = "w400dp-h1150dp-xhdpi") fun manualAi() =
        renderAutomatic("manual_ai", com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes) { clickText(composeRule.activity.getString(R.string.vpn_route_ai_hint)) }
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun manualAiChinese() =
        renderAutomatic("manual_ai_zh", com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes) { clickText(composeRule.activity.getString(R.string.vpn_route_ai_hint)) }

    private fun renderWrongSite(name: String) = renderAutomatic(
        name, com.opsdeck.app.vpn.VpnPlace.MAINLAND, R.string.vpn_page_routes,
        change = { it.withRoutedSite(null, "shop.example.com").withRoutedSite(com.opsdeck.app.vpn.TrafficKind.CHINA, "video.example.net") }
    ) {
        clickText(composeRule.activity.getString(R.string.vpn_site_title))
        composeRule.onNode(androidx.compose.ui.test.hasSetTextAction()).performSemanticsAction(SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString("shop.example.com")) }
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(500)
    }
    @Test @Config(qualifiers = "w400dp-h1150dp-xhdpi") fun wrongSite() = renderWrongSite("wrong_site")
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1150dp-xhdpi") fun wrongSiteChinese() = renderWrongSite("wrong_site_zh")

    @Test fun vpnAdsOnly() = renderVpn("vpn_home_ads_only", ThemeMode.DARK, adBlockOnly = true)
    @Test @Config(qualifiers = TALL) fun vpnServerMe() = renderVpn("vpn_server_me", ThemeMode.DARK, R.string.vpn_page_server, session(VpnConnectionState.CONNECTED, VpnHealth.OK))
    @Test @Config(qualifiers = TALL) fun vpnServerFastest() = renderVpn("vpn_server_fastest", ThemeMode.LIGHT, R.string.vpn_page_server, rule = com.opsdeck.app.vpn.VpnServerSwitchRule.SMART_STICKY)
    @Test @Config(qualifiers = TALL) fun vpnServerCountry() = renderVpn("vpn_server_country", ThemeMode.DARK, R.string.vpn_page_server, rule = com.opsdeck.app.vpn.VpnServerSwitchRule.COUNTRY_BEST)
    @Test @Config(qualifiers = TALL) fun vpnAdBlockTall() = renderVpn("vpn_adblock_full", ThemeMode.DARK, R.string.vpn_page_adblock)
    @Test @Config(qualifiers = TALL) fun vpnAdBlockTallLight() = renderVpn("vpn_adblock_full", ThemeMode.LIGHT, R.string.vpn_page_adblock)
    @Test @Config(qualifiers = TALL) fun vpnAppsTall() = renderVpn("vpn_apps_full", ThemeMode.DARK, R.string.vpn_page_apps)
    @Test @Config(qualifiers = TALL) fun vpnAppsOnly() = renderVpn("vpn_apps_only", ThemeMode.DARK, R.string.vpn_page_apps, apps = com.opsdeck.app.vpn.PerAppProxyMode.ONLY_SELECTED)
    @Test fun vpnAppsBypass() = renderVpn("vpn_apps_bypass", ThemeMode.LIGHT, R.string.vpn_page_apps, apps = com.opsdeck.app.vpn.PerAppProxyMode.BYPASS_SELECTED)
    @Test fun vpnAppsLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        renderVpn("vpn_apps_font150", ThemeMode.DARK, R.string.vpn_page_apps, apps = com.opsdeck.app.vpn.PerAppProxyMode.ONLY_SELECTED)
    }
    @Test fun vpnAdBlockLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        renderVpn("vpn_adblock_font150", ThemeMode.DARK, R.string.vpn_page_adblock)
    }
    @Test @Config(qualifiers = TALL) fun vpnAdBlockScope() = renderVpn("vpn_adblock_scope", ThemeMode.DARK, R.string.vpn_page_adblock, apps = com.opsdeck.app.vpn.PerAppProxyMode.ONLY_SELECTED)
    @Test @Config(qualifiers = TALL) fun vpnFilterLists() = renderVpn("vpn_filter_lists", ThemeMode.DARK, R.string.vpn_page_adblock) { clickText("Filter lists") }
    @Test fun vpnBrokenSite() = renderVpn("vpn_broken_site", ThemeMode.DARK, R.string.vpn_page_adblock) { clickText("Site or app not working?") }
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1300dp-xhdpi") fun vpnAppsChinese() = renderVpn("vpn_apps_zh", ThemeMode.DARK, R.string.vpn_page_apps, apps = com.opsdeck.app.vpn.PerAppProxyMode.ONLY_SELECTED)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1300dp-xhdpi") fun vpnAdBlockChinese() = renderVpn("vpn_adblock_zh", ThemeMode.DARK, R.string.vpn_page_adblock)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h1300dp-xhdpi") fun vpnMoreChinese() = renderVpn("vpn_more_zh", ThemeMode.DARK, R.string.vpn_page_more)
    @Test @Config(qualifiers = TALL) fun vpnMoreTall() = renderVpn("vpn_more_full", ThemeMode.DARK, R.string.vpn_page_more)
    @Test fun vpnTrafficSheet() = renderVpn("vpn_traffic", ThemeMode.DARK, R.string.vpn_traffic_title)
    @Test fun vpnTrafficSheetLight() = renderVpn("vpn_traffic", ThemeMode.LIGHT, R.string.vpn_traffic_title)
    @Test fun vpnAddServerError() = render("vpn_add_server_error", ThemeMode.DARK) {
        com.opsdeck.app.ui.vpn.AddField(
            value = "hello", onValueChange = {}, label = "Paste a link", placeholder = "vless://", actionLabel = "Add", isBusy = false,
            notice = com.opsdeck.app.ui.vpn.VpnAddNotice(
                com.opsdeck.app.ui.vpn.VpnAddField.LINK, "This link does not work. It has to start with vless://, vmess://, trojan:// or ss://", isError = true
            ),
            onSubmit = {}
        )
    }
    @Test fun vpnAddServerSheet() = renderVpn("vpn_add_server", ThemeMode.DARK, R.string.vpn_page_server) {
        composeRule.onNodeWithContentDescription("Add a server").performSemanticsAction(SemanticsActions.OnClick)
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(1_000)
        clickText("Paste a link")
    }
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h860dp-xhdpi") fun vpnChinese() = renderVpn("vpn_home_zh", ThemeMode.DARK)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h860dp-xhdpi") fun vpnServerChinese() = renderVpn("vpn_server_zh", ThemeMode.DARK, R.string.vpn_page_server, rule = com.opsdeck.app.vpn.VpnServerSwitchRule.COUNTRY_BEST)
    @Test fun vpnLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        renderVpn("vpn_home_font150", ThemeMode.DARK, session = session(VpnConnectionState.CONNECTED, VpnHealth.OK))
    }
    @Test fun vpnServerLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        renderVpn("vpn_server_font150", ThemeMode.DARK, R.string.vpn_page_server)
    }
    @Test fun dashboardLargeFont() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        render("dashboard_font150", ThemeMode.DARK) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }
    }

    private fun session(state: VpnConnectionState, health: VpnHealth = VpnHealth.UNKNOWN, message: String = "") =
        VpnRuntimeSnapshot(state = state, health = health, activeProfileId = "p0", activeProfileName = "Tokyo WS", statusMessage = message,
            lastDelayMs = if (health == VpnHealth.OK) 48L else -1L, connectedSinceMs = System.currentTimeMillis() - 11_580_000L, adBlockEnabled = true, adBlockDomainCount = 214_000,
            proxyRxBytesPerSec = 1_250_000L, proxyTxBytesPerSec = 84_000L, proxyTotalRxBytes = 312_000_000L, directRxBytesPerSec = 9_000L, directTotalRxBytes = 41_000_000L)

    @Test fun vpnConnecting() = renderVpn("vpn_state_connecting", ThemeMode.DARK, session = session(VpnConnectionState.CONNECTING))
    @Test fun vpnVerifying() = renderVpn("vpn_state_verifying", ThemeMode.DARK, session = session(VpnConnectionState.CONNECTED, VpnHealth.VERIFYING))
    @Test fun vpnProtected() = renderVpn("vpn_state_protected", ThemeMode.DARK, session = session(VpnConnectionState.CONNECTED, VpnHealth.OK))
    @Test fun vpnNoTraffic() = renderVpn("vpn_state_no_traffic", ThemeMode.DARK, session = session(VpnConnectionState.CONNECTED, VpnHealth.DEGRADED))
    @Test fun vpnError() = renderVpn(
        "vpn_state_error", ThemeMode.DARK,
        session = session(VpnConnectionState.ERROR, message = "Tokyo WS has no link yet. Open Main server, then edit it or choose another one.")
    )
    @Test @Config(qualifiers = "w860dp-h400dp-land-xhdpi") fun vpnLandscape() = renderVpn("vpn_landscape", ThemeMode.DARK)

    /** The whole app without the server tools, on [tab]. */
    private fun renderVpnOnly(name: String, mode: ThemeMode, tab: NavTab, setupDone: Boolean = true, scope: com.opsdeck.app.model.LockScope? = null, interact: () -> Unit = {}) {
        val ctx = composeRule.activity.applicationContext
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        val now = System.currentTimeMillis()
        com.opsdeck.app.vpn.BlockedSiteLog.resetForTests()
        listOf("ads.example.com" to 9, "track.example.net" to 4, "cdn.metrics.example.org" to 1).forEachIndexed { i, (site, count) ->
            repeat(count) { com.opsdeck.app.vpn.BlockedSiteLog.add(site, now - 60_000L + i * 20_000L + it * 1_500L) }
        }
        AppContainer.get(ctx).securityPreferences.apply {
            showServerTools = false
            isVpnSetupDone = setupDone
            isLockEnabled = scope != null
            scope?.let { lockScope = it }
            periodicSyncEnabled = true
            saveVpnSettings(VpnSettings(adBlockEnabled = true, adBlockLastUpdatedMs = now - 90_000_000L))
        }
        render(name, mode, interact = {
            composeRule.onNodeWithTag("tab_${tab.name}").performSemanticsAction(SemanticsActions.OnClick)
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.waitForIdle()
            interact()
        }) { MainScreen() }
        com.opsdeck.app.vpn.BlockedSiteLog.resetForTests()
    }

    @Test fun vpnOnlySetup() = renderVpnOnly("only_setup", ThemeMode.DARK, NavTab.VPN, setupDone = false)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h860dp-xhdpi") fun vpnOnlySetupChinese() = renderVpnOnly("only_setup_zh", ThemeMode.LIGHT, NavTab.VPN, setupDone = false)
    @Test fun vpnOnlyAds() = renderVpnOnly("only_ads", ThemeMode.LIGHT, NavTab.ADBLOCK)
    @Test @Config(qualifiers = "b+zh+Hant-w400dp-h860dp-xhdpi") fun vpnOnlyAdsChinese() = renderVpnOnly("only_ads_zh", ThemeMode.DARK, NavTab.ADBLOCK)
    @Test fun vpnOnlySettings() = renderVpnOnly("only_settings", ThemeMode.DARK, NavTab.SETTINGS)
    @Test @Config(qualifiers = "w860dp-h400dp-land-xhdpi") fun vpnOnlyLandscape() = renderVpnOnly("only_landscape", ThemeMode.DARK, NavTab.VPN, setupDone = false)
    @Test fun vpnOnlyLock() = renderVpnOnly("only_lock", ThemeMode.DARK, NavTab.SETTINGS, scope = com.opsdeck.app.model.LockScope.SERVER_TOOLS)
}
