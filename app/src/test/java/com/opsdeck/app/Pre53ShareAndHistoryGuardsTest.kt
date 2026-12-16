package com.opsdeck.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.0.0-pre.53 regression checks for Android 10-16 FileProvider share-sheet URI permission
 * propagation (ConfigExportImportCard & SftpExplorerSheet) and FleetMetricsHistory backward
 * wall-clock persistence resilience.
 */
class Pre53ShareAndHistoryGuardsTest {

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "app/build.gradle.kts").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun configAndSftpShareChoosers_attachClipDataAndReadPermissionFlag() {
        val root = projectRoot()
        val configCard = File(
            root,
            "app/src/main/java/com/opsdeck/app/ui/config/ConfigExportImportCard.kt"
        ).readText()
        assertTrue(
            "ConfigExportImportCard.shareFile must attach ClipData.newRawUri",
            configCard.contains("clipData = android.content.ClipData.newRawUri(file.name, uri)")
        )
        assertTrue(
            "ConfigExportImportCard.shareFile must grant FLAG_GRANT_READ_URI_PERMISSION on chooser",
            configCard.contains("Intent.createChooser(intent, \"Share configuration\").apply {\n        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)")
        )
        assertTrue(
            "ConfigExportImportCard.shareFile must return Boolean safely via runCatching",
            configCard.contains("private fun shareFile(context: Context, file: File): Boolean = runCatching")
        )

        val sftpSheet = File(
            root,
            "app/src/main/java/com/opsdeck/app/ui/components/SftpExplorerSheet.kt"
        ).readText()
        assertTrue(
            "SftpExplorerSheet.downloadFile must attach ClipData.newRawUri",
            sftpSheet.contains("clipData = android.content.ClipData.newRawUri(item.name, uri)")
        )
        assertTrue(
            "SftpExplorerSheet.downloadFile must grant FLAG_GRANT_READ_URI_PERMISSION on chooser",
            sftpSheet.contains("addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)\n                        if (context !is android.app.Activity)")
        )
    }

    @Test
    fun fleetMetricsHistory_handlesBackwardWallClockSteps() {
        val historySrc = File(
            projectRoot(),
            "app/src/main/java/com/opsdeck/app/model/FleetMetricsHistory.kt"
        ).readText()
        assertTrue(
            "FleetMetricsHistory.record must persist when wall clock steps backward (nowMs < lastPersistMs)",
            historySrc.contains("if (forcePersist || nowMs < lastPersistMs || nowMs - lastPersistMs >= PERSIST_INTERVAL_MS)")
        )
    }
}
