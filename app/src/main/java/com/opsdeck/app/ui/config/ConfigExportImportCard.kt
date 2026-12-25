package com.opsdeck.app.ui.config

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.opsdeck.app.config.ConfigExporter
import com.opsdeck.app.config.ConfigFormat
import com.opsdeck.app.config.ConfigImporter
import com.opsdeck.app.config.ConfigSection
import com.opsdeck.app.config.ImportMode
import com.opsdeck.app.config.ImportPlan
import com.opsdeck.app.config.ImportPreview
import com.opsdeck.app.config.PasswordRequiredException
import com.opsdeck.app.ui.components.AppCard
import com.opsdeck.app.ui.components.FeedbackLevel
import com.opsdeck.app.ui.components.LocalAppMessenger
import com.opsdeck.app.ui.components.notify
import com.opsdeck.app.ui.theme.AppColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Export / import of the whole configuration as an `opsdeck-config` JSON file (see docs/config-format.md).
 * Plain exports carry no secrets; "Include VPN servers, keys and passwords" adds them, encrypted with the password.
 * Import accepts config files and always shows a preview before writing.
 */
@Composable
fun ConfigExportImportCard(onImported: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messenger = LocalAppMessenger.current

    var password by remember { mutableStateOf("") }
    var repeatPassword by remember { mutableStateOf("") }
    var maskPassword by remember { mutableStateOf(true) }
    var includeSecrets by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf<ImportPlan?>(null) }
    var preview by remember { mutableStateOf<ImportPreview?>(null) }
    var pendingRaw by remember { mutableStateOf<String?>(null) }
    var pendingEncryptedError by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val modes = remember { mutableStateMapOf<ConfigSection, ImportMode>() }

    fun exportOptions(): ConfigExporter.Options =
        if (includeSecrets) ConfigExporter.Options(ConfigExporter.SecretsMode.ENCRYPTED, password) else ConfigExporter.Options()

    fun secretsPasswordOk(): Boolean {
        if (includeSecrets && (password.isBlank() || password.length < ConfigFormat.MIN_SECRETS_PASSWORD_LEN)) {
            messenger.notify(context, "Password must be at least ${ConfigFormat.MIN_SECRETS_PASSWORD_LEN} non-whitespace characters", FeedbackLevel.ERROR)
            return false
        }
        if (includeSecrets && repeatPassword != password) {
            messenger.notify(context, "The two passwords are different", FeedbackLevel.ERROR)
            return false
        }
        return true
    }

    /** Without the password step the file cannot restore a server: say so while the user can still export again. */
    fun notifyExported() {
        if (includeSecrets) {
            password = ""
            repeatPassword = ""
            messenger.notify(context, "Configuration exported. Without the password its servers and keys cannot be restored", FeedbackLevel.SUCCESS)
        } else {
            messenger.notify(context, "Exported without VPN servers, keys and passwords. Turn on the switch to include them", FeedbackLevel.WARNING)
        }
    }

    fun runBusy(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ConfigFormat.MIME_TYPE)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runBusy {
            val res = withContext(Dispatchers.IO) {
                runCatching { writeExportDocument(context, uri) { ConfigExporter.export(context, exportOptions()) } }
            }
            res.onSuccess { notifyExported() }.onFailure { messenger.notify(context, it.message ?: "Export failed", FeedbackLevel.ERROR) }
        }
    }

    suspend fun prepareImportNow(raw: String, withoutSecrets: Boolean) {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val p = ConfigImporter.prepare(raw, password.ifEmpty { null }, importWithoutSecrets = withoutSecrets)
                    p to ConfigImporter.preview(context, p, p.defaultModes())
                }
            }
            res.onSuccess { (p, pv) ->
                pendingRaw = null
                pendingEncryptedError = null
                modes.clear()
                modes.putAll(p.defaultModes())
                plan = p
                preview = pv
            }.onFailure { err ->
                val isWrongSecretsPass = err is com.opsdeck.app.config.SecretsCodec.WrongPasswordException
                if (err is PasswordRequiredException) {
                    pendingEncryptedError = if (password.isNotEmpty()) err.message else null
                    pendingRaw = raw
                } else if (isWrongSecretsPass) {
                    pendingEncryptedError = err.message ?: "Wrong password — try again"
                    pendingRaw = raw
                } else {
                    pendingRaw = null
                    pendingEncryptedError = null
                    messenger.notify(context, err.message ?: "Import failed", FeedbackLevel.ERROR)
                }
            }
    }

    fun prepareImport(raw: String, withoutSecrets: Boolean) {
        runBusy { prepareImportNow(raw, withoutSecrets) }
    }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runBusy {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        com.opsdeck.app.config.ConfigParser.readBoundedUtf8(input, ConfigFormat.MAX_FILE_BYTES)
                    } ?: throw IllegalStateException("Could not read selected file")
                }
            }
            val text = raw.getOrElse {
                messenger.notify(context, it.message ?: "Could not read file", FeedbackLevel.ERROR)
                return@runBusy
            }
            prepareImportNow(text, withoutSecrets = false)
        }
    }

    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.SwapVert, contentDescription = null, tint = AppColors.primary, modifier = Modifier.size(18.dp))
            Column {
                Text("Config Export & Import (.json)", style = MaterialTheme.typography.titleMedium, color = AppColors.textPrimary)
                Text(
                    "Whole configuration as opsdeck-config JSON. Imports .json with a preview first.",
                    style = MaterialTheme.typography.bodySmall, color = AppColors.textSecondary
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Secrets / backup password", fontSize = 12.sp) },
            visualTransformation = if (maskPassword) PasswordVisualTransformation() else VisualTransformation.None,
            trailingIcon = {
                IconButton(onClick = { maskPassword = !maskPassword }) {
                    Icon(
                        imageVector = if (maskPassword) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = if (maskPassword) "Show password" else "Hide password",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        )
        // Whole row toggles and TalkBack reads the label with the switch: this decides whether secrets leave the device
        SettingSwitchRow(
            title = "Include VPN servers, keys and passwords (encrypted)",
            checked = includeSecrets,
            onCheckedChange = { includeSecrets = it },
            secondary = true
        )
        if (includeSecrets) {
            OutlinedTextField(
                value = repeatPassword,
                onValueChange = { repeatPassword = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Repeat password", fontSize = 12.sp) },
                isError = repeatPassword.isNotEmpty() && repeatPassword != password,
                visualTransformation = if (maskPassword) PasswordVisualTransformation() else VisualTransformation.None
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                enabled = !busy,
                modifier = Modifier.weight(1f),
                onClick = { if (secretsPasswordOk()) saveLauncher.launch(exportFileName()) }
            ) { Text("Export") }
            OutlinedButton(
                enabled = !busy,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (secretsPasswordOk()) runBusy {
                        val res = withContext(Dispatchers.IO) { runCatching { writeShareFile(context, ConfigExporter.export(context, exportOptions())) } }
                        res.onSuccess { file ->
                            if (shareFile(context, file)) {
                                notifyExported()
                            } else {
                                messenger.notify(context, "No app available to share configuration", FeedbackLevel.WARNING)
                            }
                        }
                            .onFailure { messenger.notify(context, it.message ?: "Share failed", FeedbackLevel.ERROR) }
                    }
                }
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(" Share")
            }
            OutlinedButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = { openLauncher.launch(arrayOf("*/*")) }) { Text("Import") }
        }
        if (remember(context) { com.opsdeck.app.config.BuiltInSeed.isBundled(context) }) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { confirmReset = true }) {
                Text("Reset to built-in data")
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset to built-in data?") },
            text = { Text("Every section is replaced with the data bundled in this build (fleet, keys, VPN, cloud, settings). Export first if you want to keep current changes.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    runBusy {
                        val outcome = withContext(Dispatchers.IO) { com.opsdeck.app.config.BuiltInSeed.resetToBuiltIn(context) }
                        when (outcome) {
                            is com.opsdeck.app.config.BuiltInSeed.Outcome.Applied -> {
                                messenger.notify(context, "Built-in data restored. " + outcome.summary.describe(), FeedbackLevel.SUCCESS)
                                onImported()
                            }
                            is com.opsdeck.app.config.BuiltInSeed.Outcome.Failed ->
                                messenger.notify(context, outcome.error.message ?: "Reset failed", FeedbackLevel.ERROR)
                            else -> messenger.notify(context, "No built-in data is bundled in this build", FeedbackLevel.ERROR)
                        }
                    }
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }

    pendingRaw?.let { raw ->
        AlertDialog(
            onDismissRequest = {
                if (!busy) {
                    pendingRaw = null
                    pendingEncryptedError = null
                }
            },
            title = { Text("Encrypted secrets") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter the export password to include credentials, or import everything except credentials.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppColors.textSecondary
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            pendingEncryptedError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Password", fontSize = 12.sp) },
                        isError = pendingEncryptedError != null,
                        visualTransformation = if (maskPassword) PasswordVisualTransformation() else VisualTransformation.None,
                        trailingIcon = {
                            IconButton(onClick = { maskPassword = !maskPassword }) {
                                Icon(
                                    imageVector = if (maskPassword) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = if (maskPassword) "Show password" else "Hide password",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    )
                    pendingEncryptedError?.let { errMsg ->
                        Text(errMsg, fontSize = 12.sp, color = AppColors.danger)
                    }
                    TextButton(
                        enabled = !busy,
                        onClick = { prepareImport(raw, withoutSecrets = true) }
                    ) {
                        Text("Import without secrets")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && password.isNotEmpty(),
                    onClick = { prepareImport(raw, withoutSecrets = false) }
                ) {
                    Text("Unlock & Preview")
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = {
                    pendingRaw = null
                    pendingEncryptedError = null
                }) { Text("Cancel") }
            }
        )
    }

    val currentPlan = plan
    val currentPreview = preview
    // Recompute the dry-run whenever a section's mode changes, so Replace shows what it would remove
    val modesSnapshot = modes.toMap()
    androidx.compose.runtime.LaunchedEffect(currentPlan, modesSnapshot) {
        val p = currentPlan ?: return@LaunchedEffect
        try {
            val next = withContext(Dispatchers.IO) { ConfigImporter.preview(context, p, modesSnapshot) }
            if (plan === p) preview = next
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            com.opsdeck.app.model.SafeLog.d("ConfigExportImportCard", "L292: ${e.javaClass.simpleName}")
            // Keep prior preview if dry-run fails transiently
        }
    }
    if (currentPlan != null && currentPreview != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) { plan = null; preview = null } },
            title = { Text("Import preview") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 460.dp)) {
                    item(key = "preset_bar") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = false,
                                onClick = { applyBulkImportPreset(modes, currentPreview, BulkImportPreset.MERGE_ALL) },
                                label = { Text("Merge All", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = false,
                                onClick = { applyBulkImportPreset(modes, currentPreview, BulkImportPreset.REPLACE_ALL) },
                                label = { Text("Replace All", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = false,
                                onClick = { applyBulkImportPreset(modes, currentPreview, BulkImportPreset.SKIP_UNCHANGED) },
                                label = { Text("Skip Unchanged", fontSize = 12.sp) }
                            )
                        }
                    }
                    if (currentPreview.warnings.isNotEmpty()) {
                        itemsIndexed(currentPreview.warnings, key = { idx, _ -> "warn_$idx" }) { _, w ->
                            Text("⚠ $w", fontSize = 12.sp, color = AppColors.textSecondary)
                        }
                    }
                    items(currentPreview.sections, key = { it.section.name }) { sp ->
                        val mode = modes[sp.section] ?: ImportMode.SKIP
                        Column(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .toggleable(
                                            value = mode != ImportMode.SKIP,
                                            role = Role.Checkbox,
                                            onValueChange = { on -> modes[sp.section] = if (on) ImportMode.MERGE else ImportMode.SKIP }
                                        ),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(checked = mode != ImportMode.SKIP, onCheckedChange = null)
                                    Text(sp.section.title, style = MaterialTheme.typography.bodyMedium)
                                }
                                if (mode != ImportMode.SKIP) {
                                    FilterChip(selected = mode == ImportMode.MERGE, onClick = { modes[sp.section] = ImportMode.MERGE }, label = { Text("Merge", fontSize = 12.sp) })
                                    FilterChip(selected = mode == ImportMode.REPLACE, onClick = { modes[sp.section] = ImportMode.REPLACE }, label = { Text("Replace", fontSize = 12.sp) })
                                }
                            }
                            val summary = formatSectionDiffSummary(sp, mode)
                            Text(summary, fontSize = 12.sp, color = AppColors.textSecondary, modifier = Modifier.padding(start = 48.dp, bottom = 6.dp))
                            sp.warnings.forEach { w ->
                                Text("⚠ $w", fontSize = 12.sp, color = AppColors.warning, modifier = Modifier.padding(start = 48.dp, bottom = 6.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                val activeCount = modes.values.count { it != ImportMode.SKIP }
                TextButton(enabled = !busy && activeCount > 0, onClick = {
                    val chosen = modes.toMap()
                    runBusy {
                        val res = withContext(Dispatchers.IO) { runCatching { ConfigImporter.apply(context, currentPlan, chosen) } }
                        res.onSuccess { summary ->
                            plan = null
                            preview = null
                            password = ""
                            messenger.notify(context, summary.describe(), if (summary.isIncomplete) FeedbackLevel.WARNING else FeedbackLevel.SUCCESS)
                            onImported()
                        }.onFailure { messenger.notify(context, it.message ?: "Import failed", FeedbackLevel.ERROR) }
                    }
                }) { Text("Apply ($activeCount)") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { plan = null; preview = null }) { Text("Cancel") } }
        )
    }
}

private fun exportFileName(): String =
    "opsdeck-config-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + "." + ConfigFormat.FILE_EXTENSION

/**
 * Fills a document the system picker just created. "wt" cuts off the rest of a longer file that is overwritten. When
 * writing fails, the empty or half-written file is removed; an existing file is not touched if [content] itself fails.
 */
internal fun writeExportDocument(context: Context, uri: android.net.Uri, content: () -> String) {
    val resolver = context.contentResolver
    fun delete() = runCatching { android.provider.DocumentsContract.deleteDocument(resolver, uri) }
    val bytes = try {
        content().toByteArray(Charsets.UTF_8)
    } catch (e: Exception) {
        val size = runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull()
        if (size == 0L) delete()
        throw e
    }
    try {
        resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IllegalStateException("Could not open destination file")
    } catch (e: Exception) {
        delete()
        throw e
    }
}

private fun writeShareFile(context: Context, json: String): File {
    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
    dir.listFiles()?.filter { it.name.startsWith("opsdeck-config-") }?.forEach { it.delete() }
    return File(dir, exportFileName()).apply { writeText(json, Charsets.UTF_8) }
}

private fun shareFile(context: Context, file: File): Boolean = runCatching {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = ConfigFormat.MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        clipData = android.content.ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, "Share configuration").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
}.isSuccess

internal enum class BulkImportPreset { MERGE_ALL, REPLACE_ALL, SKIP_UNCHANGED }

internal fun applyBulkImportPreset(
    modes: MutableMap<ConfigSection, ImportMode>,
    preview: ImportPreview,
    preset: BulkImportPreset
) {
    preview.sections.forEach { sp ->
        modes[sp.section] = when (preset) {
            BulkImportPreset.MERGE_ALL -> ImportMode.MERGE
            BulkImportPreset.REPLACE_ALL -> ImportMode.REPLACE
            BulkImportPreset.SKIP_UNCHANGED -> {
                if (sp.hasChanges) {
                    val cur = modes[sp.section]
                    if (cur == null || cur == ImportMode.SKIP) ImportMode.MERGE else cur
                } else {
                    ImportMode.SKIP
                }
            }
        }
    }
}

internal fun formatSectionDiffSummary(sp: com.opsdeck.app.config.SectionPreview, mode: ImportMode): String {
    if (mode == ImportMode.SKIP) return "skipped"
    return buildList {
        if (sp.added.isNotEmpty()) add("+${sp.added.size} new (${sp.added.take(2).joinToString()})")
        if (sp.changed.isNotEmpty()) add("~${sp.changed.size} changed (${sp.changed.take(2).joinToString()})")
        if (sp.removed.isNotEmpty() && mode == ImportMode.REPLACE) add("-${sp.removed.size} removed")
        if (sp.changedFields.isNotEmpty()) add("fields: " + sp.changedFields.joinToString())
        if (sp.updatesSecrets) add("credentials")
        if (sp.skippedServers.isNotEmpty()) {
            add("${sp.skippedServers.size} server(s) skipped, no link in the file (${sp.skippedServers.take(2).joinToString()})")
        }
        if (isEmpty()) add("no changes")
    }.joinToString(" · ")
}
