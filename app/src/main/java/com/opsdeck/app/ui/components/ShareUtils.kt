package com.opsdeck.app.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.content.Context
import android.content.Intent
import android.widget.Toast
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.core.content.FileProvider
import com.opsdeck.app.model.FleetNode
import com.opsdeck.app.model.SafeLog
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

object ShareUtils {

    private const val SHARED_DIR = "shared"

    /** Captures the activity window (PixelCopy on API 26+, view draw before that) and opens the share sheet. */
    suspend fun shareScreenshot(activity: Activity): Boolean {
        val view = activity.window.decorView
        if (view.width <= 0 || view.height <= 0) return false
        val bitmap = createBitmap(view.width, view.height)
        try {
            val captured = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                suspendCancellableCoroutine { cont ->
                    try {
                        PixelCopy.request(activity.window, bitmap, { result ->
                            if (cont.isActive) cont.resume(result == PixelCopy.SUCCESS)
                        }, Handler(Looper.getMainLooper()))
                    } catch (e: Throwable) {
                        com.opsdeck.app.model.SafeLog.d("ShareUtils", "L45: ${e.javaClass.simpleName}")
                        if (cont.isActive) cont.resume(false)
                    }
                }
            } else {
                view.draw(Canvas(bitmap))
                true
            }
            if (!captured) return false

            // PNG encoding takes a few hundred ms on large screens, so keep it off the main thread
            val file = withContext(Dispatchers.IO) {
                val dir = File(activity.cacheDir, SHARED_DIR).apply { mkdirs() }
                dir.listFiles()?.forEach { existing ->
                    if (existing.isFile && existing.name.startsWith("opsdeck-") && existing.name.endsWith(".png")) {
                        existing.delete()
                    }
                }
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                File(dir, "opsdeck-$stamp.png").also { out ->
                    out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("OpsDeck screenshot", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                val chooser = Intent.createChooser(send, "Share screenshot")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                activity.startActivity(chooser)
                return true
            } catch (_: ActivityNotFoundException) {
                return false
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private val SENSITIVE_CLIP_LABELS = listOf("key", "token", "password", "passphrase", "secret", "pin", "credential")

    internal fun isSensitiveClipboardPayload(text: String, label: String = "Text"): Boolean =
        SENSITIVE_CLIP_LABELS.any { label.contains(it, ignoreCase = true) } ||
            text.startsWith("vless://", ignoreCase = true) ||
            text.startsWith("vmess://", ignoreCase = true) ||
            text.startsWith("trojan://", ignoreCase = true) ||
            text.startsWith("ss://", ignoreCase = true) ||
            text.startsWith("tskey-", ignoreCase = true) ||
            text.contains("PRIVATE KEY", ignoreCase = true)

    /**
     * Formats the pre-Android 13 clipboard confirmation text while redacting sensitive values
     * (`vless://` links, SSH private keys, passwords, tokens, or payloads > 48 chars).
     */
    internal fun formatClipboardConfirmation(text: String, label: String = "Text"): String {
        val isSensitive = isSensitiveClipboardPayload(text, label)
        return if (!isSensitive && text.length <= 48) "Copied: $text" else "Copied $label"
    }

    /**
     * Copies [text] to the system clipboard, marking sensitive payloads with
     * `EXTRA_IS_SENSITIVE` so Android 13+ hides secrets from the clipboard preview overlay,
     * and optionally shows a masked confirmation toast on Android < 13.
     */
    fun copyToClipboard(
        context: Context,
        text: String,
        label: String = "Text",
        showLegacyToast: Boolean = true
    ): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = ClipData.newPlainText(label, text)
        val sensitive = isSensitiveClipboardPayload(text, label)
        val clipTag = if (sensitive) java.util.UUID.randomUUID().toString() else null
        if (sensitive) {
            val extraKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ClipDescription.EXTRA_IS_SENSITIVE
            } else {
                "android.content.extra.IS_SENSITIVE"
            }
            clip.description.extras = PersistableBundle().apply {
                putBoolean(extraKey, true)
                putString(EXTRA_OPSDECK_CLIP_TAG, clipTag)
            }
        }
        clipboard.setPrimaryClip(clip)
        if (clipTag != null) scheduleSensitiveClipClear(clipboard, clipTag, text)
        if (showLegacyToast && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, formatClipboardConfirmation(text, label), Toast.LENGTH_SHORT).show()
        }
        return true
    }

    /** Sensitive clips (keys, tokens, proxy URIs) are cleared after this long if they are still on the clipboard. */
    internal const val SENSITIVE_CLIP_CLEAR_MS = 45_000L
    private const val EXTRA_OPSDECK_CLIP_TAG = "com.opsdeck.app.extra.CLIP_TAG"

    private fun scheduleSensitiveClipClear(clipboard: ClipboardManager, tag: String, text: String) {
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    // Compare our unique tag, never the content, and only clear a clip that is still ours
                    clearIfOurs(clipboard, tag)
                } else {
                    val current = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    if (current == text) clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }, SENSITIVE_CLIP_CLEAR_MS)
    }

    /** A clip whose time is over while another app was open. */
    @Volatile
    private var expiredClipTag: String? = null

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun clearIfOurs(clipboard: ClipboardManager, tag: String) {
        // From Android 10 on, an app in the background sees no clipboard and cannot clear it either
        val clip = clipboard.primaryClipDescription
        expiredClipTag = if (clip == null) tag else null
        if (clip?.extras?.getString(EXTRA_OPSDECK_CLIP_TAG) == tag) clipboard.clearPrimaryClip()
    }

    /** Call it when the app is in front again: clears a sensitive clip that could not be cleared in time. */
    fun clearExpiredClip(context: Context) {
        val tag = expiredClipTag ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        runCatching { clearIfOurs(clipboard, tag) }
    }

    fun shareText(context: Context, subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            context.startActivity(Intent.createChooser(send, subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show()
        }
    }

    /** Shares [text] as a file, because long texts are cut off or refused by some apps. Returns false when nothing can take it. */
    suspend fun shareTextFile(context: Context, fileName: String, text: String): Boolean = try {
        val uri = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, SHARED_DIR).apply { mkdirs() }
            dir.listFiles()?.filter { it.name.startsWith("opsdeck-vpn-report-") }?.forEach { it.delete() }
            val file = File(dir, fileName).apply { writeText(text, Charsets.UTF_8) }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            clipData = ClipData.newRawUri(fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(send, fileName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        true
    } catch (e: IOException) {
        SafeLog.w("ShareUtils", "shareTextFile", e)
        false
    } catch (e: ActivityNotFoundException) {
        SafeLog.w("ShareUtils", "shareTextFile", e)
        false
    }

    /** Plain-text node status report for incident chats / tickets. Contains no credentials. */
    fun nodeReport(node: FleetNode): String {
        val r = node.resources
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(if (r.probedAtMs > 0) r.probedAtMs else System.currentTimeMillis()))
        return buildString {
            appendLine("${node.hostname} — ${node.healthLabel()} (${node.regionDisplayName})")
            appendLine("Checked: $stamp")
            appendLine("Status: ${node.status} · SSH: ${node.sshState().label} · Ping: ${if (node.networkSpeed.pingMs >= 0) "${node.networkSpeed.pingMs} ms" else "n/a"}")
            appendLine("CPU: ${formatPercent(r.cpuFraction)}% · Memory: ${formatPercent(r.memoryUsedFraction)}% · Disk: ${formatPercent(r.diskUsedFraction)}% (${r.diskFree} free)")
            if (r.temperatureC > 0) appendLine("Temperature: ${r.temperatureC.toInt()}°C")
            appendLine("Uptime: ${r.uptime} · Containers running: ${r.dockerContainers}")
            if (r.failedServicesCount > 0) appendLine("Failed systemd units: ${r.failedServicesCount}")
            if (r.rebootRequired) appendLine("Kernel reboot pending")
            appendLine("Kernel: ${node.kernel} (${node.architecture})")
            append("Addresses: TS ${node.tailscaleIp} · Public ${node.publicIp}")
        }
    }
}
