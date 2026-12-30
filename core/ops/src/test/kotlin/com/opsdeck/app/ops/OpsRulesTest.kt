package com.opsdeck.app.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `:core:ops` holds the kinds of alerts, the health limits and the tasks for servers, with no app types. */
class OpsRulesTest {

    /** What users muted is saved under these names. A changed one would bring their muted alerts back. */
    @Test
    fun `the saved names of alerts stay as they are`() {
        assertEquals(
            listOf(
                "offline_|Node Disconnected", "cpu_|High CPU Usage", "cpu_|High CPU Load", "disk_|Low Disk Space", "temp_|High Temperature",
                "mem_|Low Available Memory", "swap_|High Swap Memory Usage", "dns_|Cloudflare DNS Misconfiguration",
                "reboot_|Kernel Reboot Required", "failed_svc_|Failed Systemd Services", "ssh_brute_|SSH Brute Force Attempts",
                "cert_|TLS Certificate Expiry", "cert_|TLS Certificate Trust", "baseline_|Baseline Probe"
            ),
            AlertKind.entries.map { "${it.idPrefix}|${it.savedName}" }
        )
        assertEquals("disk_web1", AlertKind.DISK.alertId("web1"))
        assertEquals("web1|Low Disk Space", AlertKind.DISK.incidentId("web1"))
    }

    @Test
    fun `every alert says in plain words what is wrong and has a button`() {
        AlertKind.entries.forEach { kind ->
            assertTrue(kind.name, kind.label.isNotBlank() && kind.label != kind.savedName)
            assertTrue(kind.name, kind.fix.label.isNotBlank())
        }
    }

    @Test
    fun `whatever interrupts something asks first`() {
        val asking = setOf(
            ServerTask.RELOAD_FIREWALL, ServerTask.RESTART_XRAY, ServerTask.RESTART_OLLAMA, ServerTask.RESTART_LITELLM, ServerTask.REBOOT
        )
        ServerTask.entries.forEach { task ->
            if (task in asking) assertTrue(task.name, assertNotNullQuestion(task).warning("web1").contains("web1")) else assertNull(task.name, task.question)
            assertTrue(task.name, task.command.isNotBlank() && task.timeoutMs >= 10_000L)
        }
    }

    private fun assertNotNullQuestion(task: ServerTask): TaskQuestion {
        assertNotNull(task.name, task.question)
        return requireNotNull(task.question)
    }

    @Test
    fun `a limit is reached at its number`() {
        assertNull(HealthLimits.DISK_PERCENT.severityOf(79.9))
        assertEquals(AlertSeverity.WARNING, HealthLimits.DISK_PERCENT.severityOf(80.0))
        assertEquals(AlertSeverity.CRITICAL, HealthLimits.DISK_PERCENT.severityOf(90.0))
    }
}
