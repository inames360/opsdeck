package com.opsdeck.app.model

import com.opsdeck.app.ui.components.LogSeverityFilter
import com.opsdeck.app.ui.components.SftpPathHelper
import com.opsdeck.app.ui.components.buildContainerLogsCommand
import com.opsdeck.app.ui.components.filterLogLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Pre88SftpAndDiagnosticsTest {

    @Test
    fun sftpClient_normalizesRemotePathsAndRejectsNul() {
        assertEquals("", RemoteFiles.normalizeSafeRemotePath("/etc/passwd\u0000"))
        assertEquals("/etc/xray/config.json", RemoteFiles.normalizeSafeRemotePath("/etc//xray/../xray/config.json"))
        assertEquals("/", RemoteFiles.normalizeSafeRemotePath("/tmp/.."))
    }

    @Test
    fun sftpPathHelper_formatsSizesAndComputesBoundedProgress() {
        assertEquals("DIR", SftpPathHelper.formatEntrySize(isDir = true, sizeBytes = 4096L))
        assertEquals("0 B", SftpPathHelper.formatEntrySize(isDir = false, sizeBytes = -10L))
        assertEquals("512 B", SftpPathHelper.formatEntrySize(isDir = false, sizeBytes = 512L))
        assertEquals("2 KB", SftpPathHelper.formatEntrySize(isDir = false, sizeBytes = 2048L))
        assertEquals("1.5 MB", SftpPathHelper.formatEntrySize(isDir = false, sizeBytes = 1572864L))

        assertEquals(0, SftpPathHelper.computeTransferPercent(0L, 0L))
        assertEquals(0, SftpPathHelper.computeTransferPercent(100L, 0L))
        assertEquals(0, SftpPathHelper.computeTransferPercent(-5L, 100L))
        assertEquals(50, SftpPathHelper.computeTransferPercent(5_000_000_000L, 10_000_000_000L))
        assertEquals(100, SftpPathHelper.computeTransferPercent(150L, 100L))
    }

    @Test
    fun sftpPathHelper_validatesAndSanitizesNames() {
        assertEquals("/var/log", SftpPathHelper.normalizePath("/var/log\u0000/./"))
        assertFalse(SftpPathHelper.isValidEntryName(".."))
        assertFalse(SftpPathHelper.isValidEntryName("bad/name"))
        assertTrue(SftpPathHelper.isValidEntryName("nginx.conf"))
        assertEquals("upload", SftpPathHelper.sanitizeFileName("../.."))
        assertEquals("report.txt", SftpPathHelper.sanitizeFileName("/tmp/dir/report.txt"))
    }

    @Test
    fun containerLogs_filtersSeverityAndQuotesContainerNames() {
        val lines = listOf(
            "2026-12-08 INFO server started",
            "2026-12-08 WARN high memory usage",
            "2026-12-08 ERROR connection refused"
        )
        assertEquals(1, filterLogLines(lines, "", LogSeverityFilter.ERRORS).size)
        assertEquals(2, filterLogLines(lines, "", LogSeverityFilter.WARNINGS).size)
        assertEquals(1, filterLogLines(lines, "memory", LogSeverityFilter.ALL).size)

        val cmd = buildContainerLogsCommand("my'app")
        assertTrue(cmd.contains("'my'\\''app'"))
    }
}
