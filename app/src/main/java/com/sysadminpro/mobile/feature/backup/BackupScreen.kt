package com.sysadminpro.mobile.feature.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.util.AppFiles
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.KeyValue
import com.sysadminpro.mobile.ui.components.ScrollColumn
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.SwitchRow
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BackupViewModel @Inject constructor(private val backup: BackupManager, db: AppDatabase) : ViewModel() {
    val folders = db.folders().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    val preview = MutableStateFlow<ImportPreview?>(null)
    val result = MutableStateFlow<ImportResult?>(null)
    val pendingUri = MutableStateFlow<Uri?>(null)

    fun export(ids: List<Long>, uri: Uri, password: String?, logs: Boolean) = viewModelScope.launch {
        busy.value = true; error.value = null
        try { message.value = backup.export(ids, uri, password?.takeIf { it.isNotEmpty() }?.toCharArray(), logs) } catch (e: Exception) { error.value = e.message }
        busy.value = false
    }

    fun previewImport(uri: Uri, password: String?) = viewModelScope.launch {
        busy.value = true; error.value = null; result.value = null
        try {
            if (password == null && backup.isEncrypted(uri)) { pendingUri.value = uri } else { preview.value = backup.preview(uri, password?.toCharArray()); pendingUri.value = null }
        } catch (e: Exception) { error.value = e.message }
        busy.value = false
    }

    fun restore(merge: Boolean, prefs: Boolean) = viewModelScope.launch {
        val p = preview.value ?: return@launch
        busy.value = true
        try { result.value = backup.restore(p, merge, prefs); preview.value = null } catch (e: Exception) { error.value = e.message }
        busy.value = false
    }
}

@Composable
fun BackupScreen(folderId: Long, vm: BackupViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val folders by vm.folders.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    val pending by vm.pendingUri.collectAsStateWithLifecycle()
    var selected by remember(folderId) { mutableStateOf(if (folderId > 0) setOf(folderId) else emptySet()) }
    var encrypt by remember { mutableStateOf(true) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var logs by remember { mutableStateOf(false) }
    var merge by remember { mutableStateOf(true) }
    var prefs by remember { mutableStateOf(false) }
    var importPw by remember { mutableStateOf("") }

    val roots = folders.filter { it.parentId == null || folders.none { p -> p.id == it.parentId } } + folders.filter { it.id == folderId && it.parentId != null }
    val name = (if (selected.size == 1) folders.firstOrNull { it.id == selected.first() }?.name else null) ?: "SysAdmin"
    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.export(selected.toList(), uri, if (encrypt) pw else null, logs)
    }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.previewImport(uri, null) }

    Column {
        AppTopBar("Backup & restore", onBack = { nav.popBackStack() })
        ScrollColumn {
            SectionCard("Export session") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Select folders (subfolders included):", style = MaterialTheme.typography.bodyMedium)
                    roots.distinctBy { it.id }.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f.id in selected, { selected = if (it) selected + f.id else selected - f.id })
                            Text(f.name)
                        }
                    }
                    TextButton(onClick = { selected = roots.map { it.id }.toSet() }) { Text("Select all") }
                    SwitchRow("Encrypt backup (AES-256)", "Password-protected; recommended", encrypt) { encrypt = it }
                    if (encrypt) {
                        Field(pw, { pw = it }, "Backup password", secret = true)
                        Field(pw2, { pw2 = it }, "Confirm password", secret = true)
                        SwitchRow("Include terminal logs", "Only allowed in encrypted backups", logs) { logs = it }
                    }
                    Text("Passwords and private keys are never exported. Profiles keep a reference to the vault credential name; re-enter secrets after restoring.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ErrorText(if (encrypt && pw.isNotEmpty() && pw.length < 8) "Use at least 8 characters" else if (encrypt && pw != pw2 && pw2.isNotEmpty()) "Passwords do not match" else null)
                    Button(modifier = Modifier.fillMaxWidth(), enabled = !busy && selected.isNotEmpty() && (!encrypt || (pw.length >= 8 && pw == pw2)),
                        onClick = { createDoc.launch("${AppFiles.safeName(name)}_Backup${if (encrypt) "_encrypted" else ""}.zip") }) { Text("Export backup…") }
                }
            }
            SectionCard("Import session") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Restore folders, SSH/RDP profiles, diagnostics, security results, reports and notes from a ZIP backup.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { openDoc.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }, enabled = !busy) { Text("Choose backup file…") }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            ErrorText(err)
            msg?.let { SectionCard { Text(it, color = MaterialTheme.colorScheme.secondary) } }
            preview?.let { p ->
                SectionCard("Backup contents") {
                    KeyValue("Created", com.sysadminpro.mobile.core.util.Fmt.dateTime(p.metadata.createdAt))
                    KeyValue("Folders", p.metadata.folders.joinToString { it.name })
                    KeyValue("SSH profiles", p.ssh.toString()); KeyValue("RDP profiles", p.rdp.toString())
                    KeyValue("Reports", p.reports.toString()); KeyValue("Terminal logs", p.logs.toString())
                    if (p.duplicates.isNotEmpty()) KeyValue("Duplicates", p.duplicates.joinToString("\n"))
                    if (p.warnings.isNotEmpty()) KeyValue("Validation", p.warnings.joinToString("\n"))
                    Spacer(Modifier.height(6.dp))
                    SwitchRow("Merge (skip duplicates)", "Off = replace top-level folders with the same name", merge) { merge = it }
                    SwitchRow("Restore preferences", null, prefs) { prefs = it }
                    Button(onClick = { vm.restore(merge, prefs) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text(if (merge) "Merge into workspace" else "Replace & restore") }
                }
            }
            result?.let { r ->
                SectionCard("Restore complete") {
                    Text("${r.folders} folder(s), ${r.profiles} profile(s) restored, ${r.skippedDuplicates} duplicate(s) skipped.")
                    if (r.secretsToReenter.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Secrets to re-enter:", style = MaterialTheme.typography.titleSmall)
                        r.secretsToReenter.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp)) }
                    }
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
    pending?.let { uri ->
        AlertDialog(onDismissRequest = { vm.pendingUri.value = null }, title = { Text("Encrypted backup") },
            text = { Field(importPw, { importPw = it }, "Backup password", secret = true) },
            confirmButton = { TextButton(onClick = { vm.previewImport(uri, importPw); importPw = "" }) { Text("Decrypt") } },
            dismissButton = { TextButton(onClick = { vm.pendingUri.value = null }) { Text("Cancel") } })
    }
}
