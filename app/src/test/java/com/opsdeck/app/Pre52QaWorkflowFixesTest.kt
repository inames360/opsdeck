package com.opsdeck.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.0.0-pre.52 QA workflow regression checks:
 * - ChangePinDialog gates dismiss/cancel/save on !working and renders "Saving…" feedback
 * - TailscaleAclSheet.openTailscaleAdminAcls returns Boolean and notifies on missing browser
 */
class Pre52QaWorkflowFixesTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun changePinDialog_blocksDismissAndDoubleSubmitWhileSaving() {
        val src = File(
            projectRoot(),
            "app/src/main/java/com/opsdeck/app/ui/components/ChangePinDialog.kt"
        ).readText()
        assertTrue(
            "AlertDialog.onDismissRequest must block dismissal while working",
            src.contains("onDismissRequest = { if (!working) onDismiss() }")
        )
        assertTrue(
            "Save PIN button must be disabled while working",
            src.contains("enabled = !working && currentPinReady()")
        )
        assertTrue(
            "Save PIN button must render Saving… feedback while working",
            src.contains("""Text(if (working) "Saving…" else "Save PIN")""")
        )
        assertTrue(
            "Cancel button must be disabled while working",
            src.contains("TextButton(onClick = onDismiss, enabled = !working)")
        )
    }

    @Test
    fun tailscaleAclSheet_reportsBrowserLaunchFailureToUser() {
        val src = File(
            projectRoot(),
            "app/src/main/java/com/opsdeck/app/ui/components/TailscaleAclSheet.kt"
        ).readText()
        assertTrue(
            "openTailscaleAdminAcls must return Boolean",
            src.contains("fun openTailscaleAdminAcls(context: Context): Boolean =")
        )
        assertTrue(
            "Web Console button must warn user when no browser is available",
            src.contains("No browser available to open Tailscale Web Console")
        )
    }
}
