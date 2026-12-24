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
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import com.opsdeck.app.ui.theme.AppColors
import com.opsdeck.app.ui.theme.OpsDeckTheme
import com.opsdeck.app.ui.theme.ThemeMode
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

    private fun render(name: String, mode: ThemeMode, content: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            OpsDeckTheme(themeMode = mode) {
                Surface(color = AppColors.background, modifier = Modifier.fillMaxSize()) { content() }
            }
        }
        composeRule.mainClock.advanceTimeBy(1_500)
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
                healthScore = FleetHealthMonitor.calculateHealthScore(nodes, alerts),
                aiStatus = SampleFleetData.aiStatus(),
                sslCerts = SampleFleetData.sslCerts(),
                fleetSeries = SampleFleetData.fleetSeries(),
                nodeBeats = SampleFleetData.nodeBeats(nodes),
                phone = SampleFleetData.phone(),
                routingMode = "dual",
                isRefreshing = false,
                lastRefreshMs = System.currentTimeMillis() - 12_000,
                liveRefreshSeconds = 60
            ),
            onRefresh = {}, onOpenAlerts = {}, onOpenNode = {}, onOpenNodes = {}, onOpenServices = {},
            onOpenSsl = {}, onOpenDns = {}, onAction = {}
        )
    }

    @Composable
    private fun Nodes() {
        FleetScreen(nodes = nodes, onNodeSelect = {}, onCopyIp = {}, onAddHost = {}, nodeBeats = SampleFleetData.nodeBeats(nodes))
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
    @Test fun dashboardLight() = render("dashboard", ThemeMode.LIGHT) { WithChrome(NavTab.DASHBOARD) { Dashboard() } }
    @Test fun nodesDark() = render("nodes", ThemeMode.DARK) { WithChrome(NavTab.NODES) { Nodes() } }
    @Test fun nodesLight() = render("nodes", ThemeMode.LIGHT) { WithChrome(NavTab.NODES) { Nodes() } }
    @Test fun servicesDark() = render("services", ThemeMode.DARK) { WithChrome(NavTab.SERVICES) { Services() } }
    @Test fun servicesLight() = render("services", ThemeMode.LIGHT) { WithChrome(NavTab.SERVICES) { Services() } }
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
    @Test fun vpnHeroDark() = render("vpn_hero", ThemeMode.DARK, hero(adBlockOnly = false))
    @Test fun vpnHeroAdsOnlyDark() = render("vpn_hero_ads_only", ThemeMode.DARK, hero(adBlockOnly = true))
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
    @Test fun nodeDetailDark() = render("sheet_node", ThemeMode.DARK) {
        OverDashboard {
            NodeDetailSheet(node = nodes.first { it.hostname == "echo" }, history = SampleFleetData.nodeHistory(), onDismiss = {}, onCopyText = {}, onOpenSshTerminal = {})
        }
    }
    @Test fun nodeDetailLight() = render("sheet_node", ThemeMode.LIGHT) {
        OverDashboard {
            NodeDetailSheet(node = nodes.first { it.hostname == "echo" }, history = SampleFleetData.nodeHistory(), onDismiss = {}, onCopyText = {}, onOpenSshTerminal = {})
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
                title = "Reboot echo?",
                message = "Active SSH and proxy sessions on echo will drop until it comes back online.",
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
}
