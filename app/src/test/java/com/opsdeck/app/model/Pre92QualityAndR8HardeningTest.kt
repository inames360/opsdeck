package com.opsdeck.app.model

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Pre92QualityAndR8HardeningTest {

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "app/proguard-rules.pro").exists()) {
            dir = dir.parentFile
        }
        return dir ?: File(".")
    }

    @Test
    fun allMainKotlinFilesStayWithin900LocCeiling() {
        val root = projectRoot()
        val sourceDirs = listOf(
            File(root, "app/src/main/java"),
            File(root, "core/common/src/main/kotlin")
        )
        val offenders = mutableListOf<String>()
        sourceDirs.forEach { dir ->
            dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
                val loc = f.readLines().size
                if (loc > 900) offenders += "${f.name}:$loc"
            }
        }
        assertTrue("Files exceeding 900 LOC: $offenders", offenders.isEmpty())

        val vpnSheet = File(root, "app/src/main/java/com/opsdeck/app/ui/components/VpnTunnelSheet.kt")
        assertTrue("VpnTunnelSheet.kt should stay <= 820 LOC after extraction", vpnSheet.readLines().size <= 820)
    }

    @Test
    fun proguardRulesProtectManifestWorkersViewModelsAndGsonModels() {
        val root = projectRoot()
        val rules = File(root, "app/proguard-rules.pro").readText()
        val required = listOf(
            "com.opsdeck.app.MainActivity",
            "com.opsdeck.app.vpn.OpsDeckVpnService",
            "com.opsdeck.app.vpn.VpnQuickSettingsTileService",
            "com.opsdeck.app.vpn.VpnBootReceiver",
            "com.opsdeck.app.vpn.VpnStatusWidgetProvider",
            "com.opsdeck.app.vpn.VpnWidgetToggleReceiver",
            "com.opsdeck.app.vpn.VpnToggleActivity",
            "com.opsdeck.app.model.**",
            "com.opsdeck.app.config.**",
            "com.opsdeck.app.vpn.**",
            "com.opsdeck.app.work.**",
            "com.opsdeck.app.domain.**",
            "androidx.work.impl.WorkDatabase_Impl",
            "com.google.gson.reflect.TypeToken",
            "@com.google.gson.annotations.SerializedName",
            "androidx.lifecycle.AndroidViewModel"
        )
        required.forEach { token ->
            assertTrue("Missing ProGuard keep rule for $token", rules.contains(token))
        }
    }
}
