package com.opsdeck.app

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.CloudflareDnsInfo
import com.opsdeck.app.model.DockerContainer
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.NodeNetworkSpeed
import com.opsdeck.app.model.NodeResources
import com.opsdeck.app.model.NodeService
import com.opsdeck.app.vpn.OpsDeckVpnService
import com.opsdeck.app.vpn.VpnConnectionState
import com.opsdeck.app.vpn.VpnProfile
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Presses everything that can be pressed on each page, two windows deep, and reports what changed. */
class RotationTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private val report = StringBuilder()
    private val exploredStates = HashSet<String>()
    private var pressed = 0
    private var silent = 0

    private data class Spot(val swipes: Int, val label: String, val nth: Int)

    @Before
    fun setUp() {
        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        runCatching {
            val policies = Class.forName("androidx.test.espresso.IdlingPolicies")
            for (name in listOf("setMasterPolicyTimeout", "setIdlingResourceTimeout")) {
                policies.getMethod(name, Long::class.javaPrimitiveType, java.util.concurrent.TimeUnit::class.java)
                    .invoke(null, 6L, java.util.concurrent.TimeUnit.SECONDS)
            }
        }.onFailure { report.appendLine("no idling policy: $it") }
    }

    @After
    fun tearDown() {
        OpsDeckVpnService.stopVpn(context)
        scenario?.close()
    }

    private fun turn(rotation: Int) {
        instrumentation.uiAutomation.setRotation(rotation)
        Thread.sleep(1_500)
        settle()
    }

    private fun selectedTab(): String? = listOf("DASHBOARD", "NODES", "SERVICES", "TOOLS", "VPN").firstOrNull { tab ->
        runCatching { rule.onNodeWithTag("tab_$tab").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) }.getOrNull() == true
    }

    private fun openLabel(part: String): Boolean {
        val label = clickables().firstOrNull { part in it } ?: return false
        press(Spot(0, label, 0))
        settle()
        return true
    }

    @Test fun everyPageTurns() {
        val steps = listOf("DASHBOARD" to null, "NODES" to null, "NODES" to "edge-1", "NODES" to "Add node", "SERVICES" to null, "TOOLS" to null, "TOOLS" to "Terminal",
            "TOOLS" to "Speed", "VPN" to null, "VPN" to "Server", "VPN" to "Apps", "VPN" to "Block ads", "VPN" to "Events", "DASHBOARD" to "Settings", "DASHBOARD" to "Diagnose", "DASHBOARD" to "NOC wall")
        for ((tab, part) in steps) {
            val line = runCatching {
                turn(android.app.UiAutomation.ROTATION_FREEZE_0)
                check(launch(tab, emptyList())) { "no launch" }
                val isOpen = part == null || openLabel(part)
                val before = snapshot()
                val tabBefore = selectedTab()
                turn(android.app.UiAutomation.ROTATION_FREEZE_90)
                val wide = snapshot()
                val tabWide = selectedTab()
                turn(android.app.UiAutomation.ROTATION_FREEZE_0)
                val after = snapshot()
                val lost = before.lines().toSet() - after.lines().toSet()
                "opened=$isOpen tab $tabBefore/$tabWide/${selectedTab()} windows ${before.lines().first()}/${wide.lines().first()}/${after.lines().first()} lost: ${lost.joinToString(" / ").take(300)}"
            }.getOrElse { "FAILED ${it.javaClass.simpleName} ${it.message?.take(200)}" }
            report.appendLine("$tab ${part.orEmpty()} -> $line")
        }
        instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        throw AssertionError("REPORT\n$report")
    }

    @Test fun typedTextSurvives() {
        check(launch("NODES", emptyList()))
        openLabel("Add node")
        val field = rule.onNode(androidx.compose.ui.test.hasText("IP address or domain", substring = true) and androidx.compose.ui.test.hasSetTextAction())
        field.performSemanticsAction(SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString("203.0.113.77")) }
        settle()
        turn(android.app.UiAutomation.ROTATION_FREEZE_90)
        report.appendLine("typed kept: ${"203.0.113.77" in snapshot()}")
        instrumentation.uiAutomation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        throw AssertionError("REPORT\n$report")
    }

    private fun seed() {
        val now = System.currentTimeMillis()
        val nodes = listOf("edge-1" to "203.0.113.10", "edge-2" to "198.51.100.20").map { (name, ip) ->
            FleetNode(
                hostname = name, publicIp = ip, tailscaleIp = "", region = "tokyo", provider = "custom", status = "online",
                roles = listOf("proxy"), sshUser = "root", sshPort = 22,
                resources = NodeResources(
                    load = 0.4, memoryAvailableMb = 900, diskFree = "12G", dockerContainers = 2, uptime = "3 days", cpuPercent = 21.0,
                    cpuCores = 2, memoryTotalMb = 2000, diskUsedPercent = 93, probedAtMs = now - 60_000L, ufwStatus = "active", ufwRules = listOf("22 ALLOW")
                ),
                networkSpeed = NodeNetworkSpeed(pingMs = 42, hopCount = 9, vpnStatus = "SSH OK"),
                containers = listOf(
                    DockerContainer("1", "xray", "teddysun/xray", "Up 3 days", "443/tcp", "1%", "30MB"),
                    DockerContainer("2", "litellm", "litellm", "Exited (1) 2 hours ago", "4000/tcp", "0%", "0MB")
                ),
                services = listOf(NodeService("docker", "runtime", "active", 0, ""), NodeService("ufw", "firewall", "active", 0, ""), NodeService("certbot", "tls", "active", 0, "")),
                cloudflareDns = CloudflareDnsInfo("mismatch (192.0.2.1)", "$name.example.com", "192.0.2.1")
            )
        }
        val container = AppContainer.get(context)
        val prefs = container.securityPreferences
        prefs.isLockEnabled = false
        prefs.showServerTools = true
        prefs.dismissedAlertsJson = "[]"
        prefs.customNodesJson = com.google.gson.Gson().toJson(nodes)
        container.fleetInventoryStore.saveCache(context, nodes)
        val link = "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?type=ws&security=tls&sni=a.example.com&host=a.example.com&path=%2F"
        prefs.updateVpnSettings {
            it.copy(
                profiles = listOf(
                    VpnProfile("p1", "Tokyo 1", link, nodeHostname = "edge-1", countryCode = "JP"),
                    VpnProfile("p2", "Paris 1", link.replace("203.0.113.10", "198.51.100.20"), countryCode = "FR")
                ),
                activeProfileId = "p1", adBlockOnlyMode = false
            )
        }
    }

    private fun launch(tab: String, path: List<Spot>): Boolean {
        val vpn = OpsDeckVpnService.state.value.state
        if (vpn != VpnConnectionState.DISCONNECTED && vpn != VpnConnectionState.ERROR) OpsDeckVpnService.stopVpn(context)
        runCatching { scenario?.close() }
        seed()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        return runCatching {
            waitFor { runCatching { rule.onNodeWithTag("tab_$tab").fetchSemanticsNode() }.isSuccess }
            rule.onNodeWithTag("tab_$tab").performClick()
            settle()
            for (spot in path) {
                repeat(spot.swipes) { swipe() }
                if (!press(spot)) return false
                settle()
            }
            true
        }.getOrElse { report.appendLine("   (could not get to ${path.map { it.label }}: ${it.javaClass.simpleName})"); false }
    }

    private fun crawl(tab: String, first: String? = null) {
        val endsAt = System.currentTimeMillis() + BUDGET_MS
        report.appendLine("##### $tab")
        val queue = ArrayDeque<List<Spot>>()
        if (first == null) {
            queue += emptyList<Spot>()
        } else {
            launch(tab, emptyList())
            val label = clickables().firstOrNull { first in it }
            if (label == null) report.appendLine("   no $first: ${clickables()}") else queue += listOf(Spot(0, label, 0))
        }
        while (queue.isNotEmpty() && System.currentTimeMillis() < endsAt) {
            val path = queue.removeFirst()
            queue += explore(tab, path, endsAt)
        }
        report.appendLine("##### $tab: pressed $pressed, without a visible change $silent, windows not opened any more ${queue.size}")
        throw AssertionError("REPORT\n$report")
    }

    private fun explore(tab: String, path: List<Spot>, endsAt: Long): List<List<Spot>> {
        val next = mutableListOf<List<Spot>>()
        if (!launch(tab, path)) return next
        val behind = if (path.isEmpty()) emptySet() else labelsBefore[path].orEmpty()
        val spots = mutableListOf<Spot>()
        val seen = HashSet<String>()
        var last = ""
        for (swipes in 0..MAX_SWIPES) {
            val now = clickables()
            val counts = HashMap<String, Int>()
            for (label in now) {
                val nth = (counts[label] ?: 0).also { counts[label] = it + 1 }
                if (label in behind || label.startsWith("tab_")) continue
                if (seen.add("$label#$nth")) spots += Spot(swipes, label, nth)
            }
            val look = snapshot()
            if (look == last) break
            last = look
            swipe()
        }
        val state = spots.map { it.label }.sorted().joinToString("|")
        if (!exploredStates.add(state)) return next
        report.appendLine("== ${path.joinToString(" > ") { it.label }.ifEmpty { "page" }} (${spots.size})")
        var isFresh = false
        for (spot in spots) {
            if (System.currentTimeMillis() > endsAt) break
            if (!isFresh && !launch(tab, path)) continue
            repeat(spot.swipes) { swipe() }
            val before = snapshot()
            val labels = clickables().toSet()
            if (!runCatching { press(spot) }.getOrDefault(false)) {
                report.appendLine("   ?? not found again: ${spot.label}")
                isFresh = false
                continue
            }
            pressed++
            var after = before
            val until = System.currentTimeMillis() + CHANGE_MS
            var hasLeft = false
            while (System.currentTimeMillis() < until) {
                Thread.sleep(120)
                val look = runCatching { snapshot() }.getOrElse { hasLeft = true; "" }
                if (look != before) { after = look; break }
            }
            settle()
            val newLabels = runCatching { clickables().toSet() - labels }.getOrElse { hasLeft = true; emptySet() }
            val change = when {
                hasLeft -> "left the app"
                after == before -> "NO CHANGE"
                else -> "ok " + difference(before, runCatching { snapshot() }.getOrDefault(after))
            }
            if (after == before && !hasLeft) silent++
            report.appendLine("   ${if (change == "NO CHANGE") "!!" else "  "} ${spot.label} [${spot.nth}] -> $change")
            if (!hasLeft && newLabels.size >= 2 && path.size < 3) {
                val step = path + spot
                labelsBefore[step] = labels
                next += step
            }
            isFresh = false
        }
        return next
    }

    private val labelsBefore = HashMap<List<Spot>, Set<String>>()

    private fun difference(before: String, after: String): String {
        val old = before.lines().toSet()
        return after.lines().filter { it !in old }.joinToString(" / ").take(150)
    }

    private fun clickNodes(): List<SemanticsNode> = rule.onAllNodes(hasClickAction().and(isEnabled())).fetchSemanticsNodes()
        .filter { it.boundsInRoot.width > 1f && it.boundsInRoot.height > 1f }

    private fun clickables(): List<String> = clickNodes().map { label(it) }

    private fun label(node: SemanticsNode): String {
        val c = node.config
        val words = c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        val tag = c.getOrNull(SemanticsProperties.TestTag).orEmpty()
        if (tag.startsWith("tab_")) return tag
        return words.joinToString(" ").replace('\n', ' ').take(70).ifBlank { tag.ifBlank { c.getOrNull(SemanticsProperties.Role)?.toString() ?: "?" } }
    }

    private fun press(spot: Spot): Boolean {
        val target = clickNodes().filter { label(it) == spot.label }.getOrNull(spot.nth) ?: return false
        val byId = SemanticsMatcher("id ${target.id}") { it.id == target.id }
        rule.onNode(byId).performSemanticsAction(SemanticsActions.OnClick)
        return true
    }

    /** Everything the screen says, with the state of its switches. */
    private fun snapshot(): String {
        val out = StringBuilder()
        val roots = rule.onAllNodes(isRoot()).fetchSemanticsNodes()
        out.appendLine("windows=${roots.size}")
        fun walk(node: SemanticsNode) {
            val c = node.config
            val parts = c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                listOfNotNull(
                    c.getOrNull(SemanticsProperties.EditableText)?.text?.let { "field:$it" },
                    c.getOrNull(SemanticsProperties.ToggleableState)?.toString(),
                    c.getOrNull(SemanticsProperties.Selected)?.let { "selected=$it" },
                    c.getOrNull(SemanticsProperties.StateDescription),
                    c.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let { "progress" }
                )
            if (parts.isNotEmpty()) out.appendLine(parts.joinToString(" ").replace('\n', ' '))
            node.children.forEach { walk(it) }
        }
        roots.forEach { walk(it) }
        return out.toString()
    }

    private fun swipe() {
        runCatching {
            val scrollable = SemanticsMatcher("scrolls down") {
                (it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f
            }
            val all = rule.onAllNodes(scrollable)
            val count = all.fetchSemanticsNodes().size
            if (count > 0) all[count - 1].performTouchInput { swipeUp(startY = bottom * 0.85f, endY = bottom * 0.25f, durationMillis = 300) }
        }
        settle()
    }

    private fun settle() {
        runCatching { rule.waitForIdle() }
        Thread.sleep(250)
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < until) {
            if (condition()) return
            Thread.sleep(150)
        }
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private companion object {
        const val BUDGET_MS = 4L * 60_000L
        const val CHANGE_MS = 1_500L
        const val MAX_SWIPES = 5
    }
}
