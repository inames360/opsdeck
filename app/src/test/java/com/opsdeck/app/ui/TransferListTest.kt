package com.opsdeck.app.ui

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.model.AppContainer
import com.opsdeck.app.model.DefaultSftpGateway
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.PartialDownload
import com.opsdeck.app.model.SftpDirectoryEntry
import com.opsdeck.app.model.SftpGateway
import com.opsdeck.app.model.SshPool
import com.opsdeck.app.model.Transfer
import com.opsdeck.app.model.TransferDirection
import com.opsdeck.app.model.TransferException
import com.opsdeck.app.model.TransferGateway
import com.opsdeck.app.model.TransferProgress
import com.opsdeck.app.model.TransferState
import com.opsdeck.app.model.UploadSource
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.SftpExplorerSheet
import com.opsdeck.app.ui.components.SftpExplorerViewModel
import com.opsdeck.app.ui.components.finishedDownload
import com.opsdeck.app.ui.components.transferEndText
import com.opsdeck.app.ui.components.transferStatusText
import com.opsdeck.app.ui.theme.OpsDeckTheme
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Uploads and downloads on the files sheet, and what the app says when they end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h1600dp")
class TransferListTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val node = FleetNode(hostname = "web", tailscaleIp = "100.64.0.10", publicIp = "192.0.2.10", status = "online")

    private fun transfer(direction: TransferDirection, state: TransferState, bytes: Long = 0L, total: Long = -1L, reason: String? = null) =
        Transfer(1L, node, "app.log", "/app.log", direction, bytes, total, state, reason, File("app.log").takeIf { direction == TransferDirection.DOWNLOAD })

    @Test
    fun aTransferSaysHowFarItIs() {
        val up = TransferDirection.UPLOAD
        val down = TransferDirection.DOWNLOAD
        assertEquals("Upload to web waits for others", transferStatusText(transfer(up, TransferState.WAITING)))
        assertEquals("Downloading from web, 50% of 2.0 MB", transferStatusText(transfer(down, TransferState.RUNNING, 1_048_576L, 2_097_152L)))
        assertEquals("Uploading to web, 3 KB", transferStatusText(transfer(up, TransferState.RUNNING, 3_072L)))
        assertEquals("Lost. Trying again.", transferStatusText(transfer(up, TransferState.RUNNING, reason = "Lost. Trying again.")))
        assertEquals("Uploaded to web (3 KB)", transferStatusText(transfer(up, TransferState.DONE, 3_072L, 3_072L)))
        assertEquals("No space", transferStatusText(transfer(up, TransferState.FAILED, reason = "No space")))
    }

    @Test
    fun theEndIsToldWhereTheListDoesNotShowIt() {
        val uploaded = transfer(TransferDirection.UPLOAD, TransferState.DONE, 3_072L, 3_072L)
        val downloaded = transfer(TransferDirection.DOWNLOAD, TransferState.DONE, 3_072L, 3_072L)
        val failed = transfer(TransferDirection.DOWNLOAD, TransferState.FAILED, reason = "No such file")
        for (isListOpen in listOf(true, false)) assertEquals("Uploaded app.log (3 KB)" to FeedbackLevel.SUCCESS, transferEndText(uploaded, isListOpen))
        assertNull(transferEndText(downloaded, isListOpen = true))
        assertNull(transferEndText(failed, isListOpen = true))
        assertEquals("Couldn't download app.log from web: No such file" to FeedbackLevel.ERROR, transferEndText(failed, isListOpen = false))
        assertEquals(FeedbackLevel.SUCCESS, transferEndText(downloaded, isListOpen = false)?.second)
        assertEquals(true, downloaded.finishedDownload(setOf(1L))?.isSaving)
        assertNull("not complete", failed.finishedDownload(emptySet()))
    }

    @Test
    fun theSheetShowsTransfersThatRanWithoutIt() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tries = AtomicInteger()
        val transfers = object : TransferGateway {
            override suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress): Long {
                tries.incrementAndGet()
                throw TransferException("Not enough free space on the server.")
            }

            override suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress): Long {
                onProgress(25L, 100L)
                awaitCancellation()
            }
        }
        val files = object : SftpGateway by DefaultSftpGateway(SshPool()) {
            override suspend fun listFiles(node: FleetNode, remotePath: String, context: Context) = listOf(SftpDirectoryEntry("notes.txt", false, 1))
        }
        val container = AppContainer(app, sftpGateway = files, transferGateway = transfers)
        container.transfers.upload(node, "/large.iso", UploadSource("large.iso") { ByteArray(0).inputStream() })
        container.transfers.download(node, "/backup.tar", "backup.tar", File(app.cacheDir, "backup.tar"))
        fun states() = container.transfers.transfers.value.map { it.state }
        fun haveStarted() = container.transfers.transfers.value.let { it[0].state == TransferState.FAILED && it[1].bytes == 25L }
        repeat(500) { if (!haveStarted()) Thread.sleep(10) }
        assertTrue(haveStarted())

        val model = SftpExplorerViewModel(app, container)
        composeRule.setContent { OpsDeckTheme { SftpExplorerSheet(node = node, onDismiss = {}, sftpViewModel = model) } }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Not enough free space on the server.").assertExists()
        composeRule.onNodeWithText("Downloading from web, 25% of 100 B").assertExists()
        composeRule.onNodeWithText("notes.txt").assertExists()

        composeRule.onNodeWithContentDescription("Try the upload of large.iso again").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) { tries.get() == 2 && states()[0] == TransferState.FAILED }
        composeRule.onNodeWithContentDescription("Cancel the download of backup.tar").performScrollTo().performClick()
        assertEquals(listOf(TransferState.FAILED, TransferState.CANCELLED), states())
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear finished").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("Transfers").fetchSemanticsNodes().isEmpty())
    }
}
