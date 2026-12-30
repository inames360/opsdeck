package com.opsdeck.app.model

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.opsdeck.app.ui.components.SftpExplorerViewModel
import com.opsdeck.app.ui.components.SftpPathHelper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** 1.0.0-rc.37: files are never replaced or damaged unasked, and a DNS change touches only the right record. */
@RunWith(RobolectricTestRunner::class)
class Rc37FilesAndCloudTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val node = FleetNode(hostname = "a", publicIp = "192.0.2.1", tailscaleIp = "", region = "", provider = "")

    @After
    fun tearDown() = AppContainer.resetForTests()

    /** Runs [command] in a real shell where sudo always refuses. */
    private fun shell(command: String): SshResult {
        val bin = File(folder.root, "bin").apply { mkdirs() }
        File(bin, "sudo").apply { writeText("#!/bin/sh\nexit 1\n"); setExecutable(true) }
        val process = ProcessBuilder("sh", "-c", command).apply { environment()["PATH"] = "${bin.path}:/usr/bin:/bin" }.start()
        val out = process.inputStream.bufferedReader().readText()
        val err = process.errorStream.bufferedReader().readText()
        return SshResult.Output(out, err, process.waitFor())
    }

    @Test
    fun `saving keeps the mode of the file and a link to it`() {
        val temp = folder.newFile("stage").apply { writeText("new") }
        val real = folder.newFile("it's real").apply { writeText("a longer old text") }
        val mode = PosixFilePermissions.fromString("rwxr-x---")
        Files.setPosixFilePermissions(real.toPath(), mode)
        val link = File(folder.root, "link")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        assertEquals(RemoteFiles.StagedCopy.DONE, RemoteFiles.stagedCopyOutcome(shell(RemoteFiles.stagedCopyCommand(temp.path, link.path))))
        assertEquals("new", real.readText())
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals(mode, Files.getPosixFilePermissions(real.toPath()))
        val failed = shell(RemoteFiles.stagedCopyCommand(temp.path, "${folder.root}/missing/file"))
        assertEquals(RemoteFiles.StagedCopy.FAILED, RemoteFiles.stagedCopyOutcome(failed))
    }

    @Test
    fun `a save that cannot work leaves the target alone`() {
        val target = folder.newFile("target").apply { writeText("old") }
        val gone = shell(RemoteFiles.stagedCopyCommand("${folder.root}/gone", target.path))
        assertEquals(RemoteFiles.StagedCopy.FAILED, RemoteFiles.stagedCopyOutcome(gone))
        assertEquals("old", target.readText())
        val directory = folder.newFolder("directory")
        // A sudo that works would put the file into the folder
        val temp = folder.newFile("stage2").apply { writeText("new") }
        val command = RemoteFiles.stagedCopyCommand(temp.path, directory.path).replace("sudo -n ", "")
        assertEquals(RemoteFiles.StagedCopy.FAILED, RemoteFiles.stagedCopyOutcome(shell(command)))
        assertEquals(0, directory.list()?.size)
    }

    @Test
    fun `a save that does not fit on the disk leaves the target alone`() {
        val target = folder.newFile("full").apply { writeText("old") }
        val temp = folder.newFile("stage3").apply { writeText("x".repeat(5_000)) }
        // A disk with 2 KB left
        val command = "df() { printf 'Filesystem\\n/dev/x 100 98 2 98%% /\\n'; }; " + RemoteFiles.stagedCopyCommand(temp.path, target.path)
        val result = shell(command)
        assertEquals(RemoteFiles.StagedCopy.FAILED, RemoteFiles.stagedCopyOutcome(result))
        assertTrue(result.stderr, "Not enough free space" in result.stderr)
        assertEquals("old", target.readText())
        temp.writeText("fits")
        assertEquals(RemoteFiles.StagedCopy.DONE, RemoteFiles.stagedCopyOutcome(shell(command)))
        assertEquals("fits", target.readText())
    }

    @Test
    fun `an account for file transfer only is recognised`() {
        fun outcome(exit: Int, out: String) = RemoteFiles.stagedCopyOutcome(SshResult.Output(out, "", exit))
        assertEquals(RemoteFiles.StagedCopy.NO_SHELL, outcome(0, ""))
        assertEquals(RemoteFiles.StagedCopy.NO_SHELL, outcome(1, "This service allows sftp connections only."))
        assertEquals(RemoteFiles.StagedCopy.FAILED, RemoteFiles.stagedCopyOutcome(SshResult.TimedOut("Command timed out")))
    }

    @Test
    fun `renaming never replaces something`() {
        val old = folder.newFile("old").apply { writeText("old") }
        val taken = folder.newFile("taken").apply { writeText("keep") }
        val deadLink = File(folder.root, "dead")
        Files.createSymbolicLink(deadLink.toPath(), File(folder.root, "nowhere").toPath())
        for (target in listOf(taken, deadLink, folder.newFolder("dir"))) {
            val result = shell(RemoteFiles.renameCommand(old.path, target.path))
            assertEquals(17, result.exitCode)
            assertTrue(result.stderr, "already exists" in result.stderr)
        }
        assertEquals("keep", taken.readText())
        assertEquals(0, shell(RemoteFiles.renameCommand(old.path, "${folder.root}/new name")).exitCode)
        assertEquals("old", File(folder.root, "new name").readText())
    }

    @Test
    fun `a file that is not UTF-8 is not opened in the editor`() {
        assertEquals("größe 中文\r\n", RemoteFiles.decodeText("größe 中文\r\n".toByteArray()))
        val failure = runCatching { RemoteFiles.decodeText("größe".toByteArray(Charsets.ISO_8859_1)) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), "Use Download" in failure?.message.orEmpty())
    }

    @Test
    fun `spaces at the ends of a name are kept`() {
        assertEquals("/data/ report ", SftpPathHelper.joinPath("/data", " report "))
        assertEquals("/data/ report ", RemoteFiles.normalizeSafeRemotePath("/data/ report "))
    }

    @Test
    fun `a long output is read to its end`() {
        val stream = ByteArray(50_000) { 'x'.code.toByte() }.inputStream()
        val text = SshStreamExecutor.readStreamBounded(stream, maxChars = 100)
        assertEquals("x".repeat(100) + "\n[Output truncated]", text)
        assertEquals("Nothing may be left for JSch to wait on", 0, stream.available())
    }

    @Test
    fun `an upload asks before it replaces a file`() {
        val uploads = java.util.concurrent.CopyOnWriteArrayList<String>()
        val failures = mutableListOf<Throwable>()
        val gateway = object : SftpGateway by DefaultSftpGateway(SshPool()) {
            override suspend fun listFiles(node: FleetNode, remotePath: String, context: Context) = listOf(SftpDirectoryEntry("app.log", false, 1))
            override suspend fun hasEntry(node: FleetNode, directory: String, name: String, context: Context) = name == "app.log"
        }
        val transfers = object : TransferGateway {
            override suspend fun upload(node: FleetNode, remotePath: String, source: UploadSource, uploadId: String, onProgress: TransferProgress): Long {
                uploads += "$remotePath ${source.open().use { String(it.readBytes()) }}"
                return 4L
            }
            override suspend fun download(node: FleetNode, remotePath: String, target: PartialDownload, onProgress: TransferProgress) = 0L
        }
        val container = AppContainer(context, sftpGateway = gateway, transferGateway = transfers)
        val model = SftpExplorerViewModel(ApplicationProvider.getApplicationContext(), container)
        val uri = Uri.parse("content://test/app.log")
        val names = object : android.content.ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) =
                android.database.MatrixCursor(arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, v: android.content.ContentValues?): Uri? = null
            override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
            override fun update(uri: Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?) = 0
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("test", names)
        fun settle() = repeat(40) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        fun upload(replacing: com.opsdeck.app.ui.components.SftpUploadConflict?) {
            shadowOf(context.contentResolver).registerInputStream(uri, "text".byteInputStream())
            model.uploadUri(node, uri, replacing, { failures += it }, {})
            settle()
        }
        model.bindHost(node, {}, {})
        settle()
        upload(null)
        val conflict = model.uiState.value.uploadConflict
        assertNotNull(conflict)
        assertTrue("$uploads", uploads.isEmpty())
        assertFalse(model.uiState.value.isLoading)
        upload(conflict)
        assertEquals(listOf("/app.log text"), uploads.toList())
        assertEquals(emptyList<Throwable>(), failures)
        assertEquals(TransferState.DONE, container.transfers.transfers.value.single().state)
        assertNull(model.uiState.value.uploadConflict)
    }

    @Test
    fun `among several DNS records only the one with the old address changes`() {
        fun record(ip: String) = CloudflareDnsClient.DnsRecordRef("id-$ip", 1, ip)
        val two = listOf(record("192.0.2.1"), record("192.0.2.2"))
        assertEquals("id-192.0.2.2", CloudflareDnsClient.recordToUpdate(two, "192.0.2.9", "192.0.2.2")?.id)
        assertNull(CloudflareDnsClient.recordToUpdate(two, "192.0.2.9", "192.0.2.7"))
        assertNull(CloudflareDnsClient.recordToUpdate(two, "192.0.2.9", ""))
        assertEquals("id-192.0.2.1", CloudflareDnsClient.recordToUpdate(two, "192.0.2.1", "192.0.2.2")?.id)
        assertEquals("id-192.0.2.1", CloudflareDnsClient.recordToUpdate(two.take(1), "192.0.2.9", "")?.id)
    }

    @Test
    fun `a new DNS record that landed in another domain is recognised`() {
        fun body(name: String) = """{"success":true,"result":{"id":"r1","name":"$name"}}"""
        assertEquals("r1", CloudflareDnsClient.misplacedRecordId(body("a.example.net.example.com"), "a.example.net"))
        assertNull(CloudflareDnsClient.misplacedRecordId(body("a.example.com"), "A.example.com"))
        assertNull(CloudflareDnsClient.misplacedRecordId("""{"success":false,"result":null}""", "a.example.com"))
        val zone = CloudflareDnsClient.parseZoneRecords(
            """{"result":[{"type":"A","name":"X.example.com","content":"192.0.2.1","proxied":true},
                {"type":"A","name":"x.example.com","content":"192.0.2.2","proxied":false},{"type":"TXT","name":"x.example.com","content":"t"}]}"""
        )
        assertEquals(listOf(true, false), zone.getValue("x.example.com").map { it.proxied })
    }

    @Test
    fun `a PIN the secure storage did not take is not reported as set`() = runBlocking {
        val field = SecurityPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }
        fun open(works: Boolean) = SecurityPreferences(context).also { prefs ->
            field.set(prefs, SecureStorage.createWithRetry(context, isTestEnvironment = works) { throw IOException("no Keystore") })
        }
        try {
            val blocked = open(works = false)
            assertFalse(blocked.setNewPin("2468"))
            assertEquals(PinState.DEFAULT_PIN, blocked.pinState)
        } finally {
            val working = open(works = true)
            assertTrue(working.setNewPin("2468"))
            assertEquals(PinState.CUSTOM_PIN, working.pinState)
            working.resetPinToDefault()
        }
    }
}
