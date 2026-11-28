package com.sysadminpro.mobile.feature.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.proto.sftp.RemoteEntry
import com.sysadminpro.mobile.proto.sftp.SftpCore
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ConfirmDialog
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.PasswordPrompt
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class LocalEntry(val name: String, val uri: Uri, val isDir: Boolean, val size: Long, val modified: Long)

@HiltViewModel
class FileManagerViewModel @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val db: AppDatabase,
    val transfers: TransferManager,
    private val vault: com.sysadminpro.mobile.core.security.VaultRepository,
) : ViewModel() {
    private val prefs = ctx.getSharedPreferences("files", Context.MODE_PRIVATE)
    val connection = MutableStateFlow<ConnectionEntity?>(null)
    val path = MutableStateFlow("")
    val entries = MutableStateFlow<List<RemoteEntry>>(emptyList())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val needPassword = MutableStateFlow(false)
    val showHidden = MutableStateFlow(false)
    val selection = MutableStateFlow<Set<String>>(emptySet())
    val localRoot = MutableStateFlow(prefs.getString("localTree", null)?.let(Uri::parse))
    val localStack = MutableStateFlow<List<DocumentFile>>(emptyList())
    val localEntries = MutableStateFlow<List<LocalEntry>>(emptyList())
    val localSelection = MutableStateFlow<Set<Uri>>(emptySet())
    private var conn: SftpConnection? = null

    fun load(connId: Long) {
        if (connection.value?.id == connId) return
        viewModelScope.launch {
            connection.value = db.connections().get(connId)
            open(null)
            refreshLocal()
        }
    }

    fun open(password: String?) {
        val c = connection.value ?: return
        viewModelScope.launch {
            loading.value = true; error.value = null
            if (!vault.ensureUnlockedFor(c.credentialId)) { error.value = "Unlock the credential vault to browse this server."; loading.value = false; return@launch }
            try {
                val sc = transfers.acquire(c, password)
                conn = sc
                val home = withContext(Dispatchers.IO) { try { sc.browser.canonicalize(".") } catch (_: Exception) { "/" } }
                navigate(home)
            } catch (e: SftpNeedsPasswordException) { needPassword.value = true }
            catch (e: com.sysadminpro.mobile.core.security.VaultLockedException) { error.value = "Credential vault is locked. Tap refresh to unlock." }
            catch (e: Exception) { error.value = "SFTP unavailable: ${SshManager.friendly(e)}" }
            loading.value = false
        }
    }

    fun navigate(p: String) {
        val sc = conn ?: return
        viewModelScope.launch {
            loading.value = true; error.value = null
            try {
                entries.value = withContext(Dispatchers.IO) { SftpCore.list(sc.browser, p, showHidden.value) }
                path.value = p; selection.value = emptySet()
            } catch (e: Exception) { error.value = remoteError(e, p) }
            loading.value = false
        }
    }

    fun refresh() { if (conn == null) open(null) else navigate(path.value) }
    fun up() = navigate(SftpCore.parent(path.value))
    fun toggleHidden() { showHidden.value = !showHidden.value; refresh() }
    fun toggle(e: RemoteEntry) { selection.value = selection.value.let { if (e.path in it) it - e.path else it + e.path } }

    private fun remoteError(e: Exception, p: String): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("Permission denied", true) -> "Permission denied: $p"
            m.contains("No such file", true) -> "Not found: $p"
            else -> SshManager.friendly(e)
        }
    }

    private fun op(label: String, block: suspend (net.schmizz.sshj.sftp.SFTPClient) -> Unit) {
        val sc = conn ?: return
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { block(sc.browser) }; toast("$label done") } catch (e: Exception) { error.value = "$label failed: ${remoteError(e, path.value)}" }
            refresh()
        }
    }

    fun mkdir(name: String) = op("Create folder") { it.mkdir(SftpCore.join(path.value, name)) }
    fun rename(e: RemoteEntry, newName: String) = op("Rename") { it.rename(e.path, SftpCore.join(SftpCore.parent(e.path), newName)) }
    fun move(paths: Collection<String>, destDir: String) = op("Move") { s -> paths.forEach { p -> s.rename(p, SftpCore.join(destDir, p.substringAfterLast('/'))) } }
    fun delete(paths: Collection<String>) = op("Delete") { s -> paths.forEach { SftpCore.deleteRecursive(s, it) } }

    fun downloadSelected(): String? {
        val c = connection.value ?: return null
        val root = currentLocalDir() ?: return "Choose a local folder for downloads first (Local tab)."
        val chosen = entries.value.filter { it.path in selection.value && !it.isDir }
        if (chosen.isEmpty()) return "Select one or more files (folders are not downloaded recursively)."
        chosen.forEach { transfers.download(c, it.path, it.name, it.size, root) }
        selection.value = emptySet()
        return "${chosen.size} download(s) queued"
    }

    fun upload(uris: List<Uri>): String {
        val c = connection.value ?: return "No connection"
        if (conn == null) return "Not connected to the server yet — fix the error above first."
        uris.forEach { transfers.upload(c, it, path.value) }
        localSelection.value = emptySet()
        return "${uris.size} upload(s) queued to ${path.value}"
    }

    // ---------------- local (Storage Access Framework)

    fun setLocalRoot(uri: Uri) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
        prefs.edit().putString("localTree", uri.toString()).apply()
        localRoot.value = uri; localStack.value = emptyList()
        refreshLocal()
    }

    /** Tree URI of the folder currently shown in the Local tab (downloads go here). */
    private fun currentLocalDir(): Uri? = localStack.value.lastOrNull()?.uri ?: localRoot.value

    fun refreshLocal() {
        val root = localRoot.value ?: return
        viewModelScope.launch {
            localEntries.value = withContext(Dispatchers.IO) {
                val dir = localStack.value.lastOrNull() ?: DocumentFile.fromTreeUri(ctx, root)
                dir?.listFiles()?.map { LocalEntry(it.name ?: "?", it.uri, it.isDirectory, it.length(), it.lastModified()) }
                    ?.sortedWith(compareByDescending<LocalEntry> { it.isDir }.thenBy { it.name.lowercase() }).orEmpty()
            }
        }
    }

    fun openLocal(e: LocalEntry) {
        val root = localRoot.value ?: return
        val parent = localStack.value.lastOrNull() ?: DocumentFile.fromTreeUri(ctx, root) ?: return
        parent.findFile(e.name)?.let { localStack.value = localStack.value + it; localSelection.value = emptySet(); refreshLocal() }
    }

    fun localUp() { if (localStack.value.isNotEmpty()) { localStack.value = localStack.value.dropLast(1); refreshLocal() } }
    fun toggleLocal(e: LocalEntry) { localSelection.value = localSelection.value.let { if (e.uri in it) it - e.uri else it + e.uri } }
    fun localPath(): String {
        val root = localRoot.value ?: return ""
        return (listOf(DocumentFile.fromTreeUri(ctx, root)?.name ?: "") + localStack.value.map { it.name ?: "" }).joinToString("/")
    }

    private fun toast(m: String) = Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()

    override fun onCleared() { connection.value?.let { if (conn != null) transfers.release(it.id) }; super.onCleared() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileManagerScreen(connId: Long, vm: FileManagerViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    LaunchedEffect(connId) { vm.load(connId) }
    val c by vm.connection.collectAsStateWithLifecycle()
    val path by vm.path.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val sel by vm.selection.collectAsStateWithLifecycle()
    val hidden by vm.showHidden.collectAsStateWithLifecycle()
    val needPw by vm.needPassword.collectAsStateWithLifecycle()
    val items by vm.transfers.items.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf(0) }
    var mkdirDlg by remember { mutableStateOf(false) }
    var renameDlg by remember { mutableStateOf<RemoteEntry?>(null) }
    var moveDlg by remember { mutableStateOf(false) }
    var deleteDlg by remember { mutableStateOf(false) }
    var goDlg by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.transfers.events.collect { snack.showSnackbar(it) } }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Toast.makeText(ctx, vm.upload(uris), Toast.LENGTH_SHORT).show()
    }
    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) vm.setLocalRoot(uri) }

    Scaffold(
        topBar = {
            AppTopBar("Files (SFTP)", c?.let { "${it.username}@${it.host}" }, onBack = { nav.popBackStack() }) {
                if (tab == 0) {
                    IconButton(onClick = { vm.toggleHidden() }) { Icon(if (hidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "Hidden files") }
                    IconButton(onClick = { vm.refresh() }) { Icon(Icons.Filled.Refresh, "Refresh") }
                }
            }
        },
        snackbarHost = { SnackbarHost(snack) },
        floatingActionButton = {
            if (tab == 0 && sel.isEmpty()) ExtendedFloatingActionButton(onClick = { pickFiles.launch(arrayOf("*/*")) }, icon = { Icon(Icons.Filled.Upload, null) }, text = { Text("Upload") })
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val activeCount = items.count { it.state.value.active }
            TabRow(selectedTabIndex = tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text("Remote") })
                Tab(tab == 1, { tab = 1 }, text = { Text("Local") })
                Tab(tab == 2, { tab = 2 }, text = { Text(if (activeCount > 0) "Transfers ($activeCount)" else "Transfers") })
            }
            when (tab) {
                0 -> {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { vm.up() }) { Icon(Icons.Filled.ArrowUpward, "Parent folder") }
                        Text(path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).combinedClickable(onClick = { goDlg = true }))
                        IconButton(onClick = { mkdirDlg = true }) { Icon(Icons.Filled.CreateNewFolder, "New folder") }
                    }
                    if (sel.isNotEmpty()) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${sel.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                        IconButton(onClick = { vm.downloadSelected()?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() } }) { Icon(Icons.Filled.Download, "Download") }
                        if (sel.size == 1) IconButton(onClick = { renameDlg = entries.firstOrNull { it.path in sel } }) { Icon(Icons.Filled.Edit, "Rename") }
                        IconButton(onClick = { moveDlg = true }) { Icon(Icons.Filled.DriveFileMove, "Move") }
                        IconButton(onClick = { deleteDlg = true }) { Icon(Icons.Filled.Delete, "Delete") }
                        IconButton(onClick = { vm.selection.value = emptySet() }) { Icon(Icons.Filled.Cancel, "Clear") }
                    }
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
                    if (!loading && entries.isEmpty() && error == null) EmptyState(Icons.Filled.FolderOpen, "Empty folder", "Upload files or create a folder.")
                    LazyColumn(Modifier.weight(1f)) {
                        items(entries, key = { it.path }) { e ->
                            val selected = e.path in sel
                            Row(Modifier.fillMaxWidth()
                                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                .combinedClickable(
                                    onClick = { if (sel.isNotEmpty()) vm.toggle(e) else if (e.isDir) vm.navigate(e.path) else vm.toggle(e) },
                                    onLongClick = { vm.toggle(e) })
                                .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(when { e.isLink -> Icons.Filled.Link; e.isDir -> Icons.Filled.Folder; else -> Icons.AutoMirrored.Filled.InsertDriveFile }, null,
                                    tint = if (e.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${e.permissions}  ${if (e.isDir) "" else Fmt.bytes(e.size) + "  "}${Fmt.dateTime(e.mtime)}", style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
                1 -> LocalPane(vm, onPickRoot = { pickTree.launch(null) }, onUpload = { uris -> Toast.makeText(ctx, vm.upload(uris), Toast.LENGTH_SHORT).show(); tab = 2 })
                2 -> TransfersPane(vm.transfers)
            }
        }
    }

    if (needPw) PasswordPrompt("SSH password", "${c?.username}@${c?.host}", onSubmit = { vm.needPassword.value = false; vm.open(it) }, onDismiss = { vm.needPassword.value = false })
    if (mkdirDlg) TextDialog("New folder", "", "Create", { vm.mkdir(it) }) { mkdirDlg = false }
    renameDlg?.let { e -> TextDialog("Rename", e.name, "Rename", { vm.rename(e, it) }) { renameDlg = null } }
    if (moveDlg) TextDialog("Move ${sel.size} item(s) to folder", path, "Move", { vm.move(sel, it) }) { moveDlg = false }
    if (goDlg) TextDialog("Go to path", path, "Open", { vm.navigate(it) }) { goDlg = false }
    if (deleteDlg) ConfirmDialog("Delete ${sel.size} item(s)?", "Folders are deleted recursively. This cannot be undone.", "Delete", destructive = true,
        onConfirm = { vm.delete(sel) }, onDismiss = { deleteDlg = false })
}

@Composable
private fun TextDialog(title: String, initial: String, confirm: String, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    var t by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Field(t, { t = it }, "Name / path") },
        confirmButton = { TextButton(onClick = { if (t.isNotBlank()) { onOk(t.trim()); onDismiss() } }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalPane(vm: FileManagerViewModel, onPickRoot: () -> Unit, onUpload: (List<Uri>) -> Unit) {
    val root by vm.localRoot.collectAsStateWithLifecycle()
    val entries by vm.localEntries.collectAsStateWithLifecycle()
    val sel by vm.localSelection.collectAsStateWithLifecycle()
    val stack by vm.localStack.collectAsStateWithLifecycle()
    val remotePath by vm.path.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        if (root == null) {
            EmptyState(Icons.Filled.FolderOpen, "Choose a local folder", "Pick a folder on this device (e.g. Download). Downloads are saved there and you can upload its files.") {
                Button(onClick = onPickRoot) { Text("Choose folder") }
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.localUp() }, enabled = stack.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up") }
            Text(vm.localPath(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1)
            TextButton(onClick = onPickRoot) { Text("Change") }
        }
        Text("Downloads are saved to this folder.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        if (sel.isNotEmpty()) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${sel.size} selected → $remotePath", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            TextButton(onClick = { onUpload(sel.toList()) }) { Icon(Icons.Filled.Upload, null); Spacer(Modifier.width(4.dp)); Text("Upload") }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(entries, key = { it.uri.toString() }) { e ->
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { if (e.isDir) vm.openLocal(e) else vm.toggleLocal(e) }, onLongClick = { if (!e.isDir) vm.toggleLocal(e) })
                    .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!e.isDir) Checkbox(checked = e.uri in sel, onCheckedChange = { vm.toggleLocal(e) }) else Spacer(Modifier.width(48.dp))
                    Icon(if (e.isDir) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = if (e.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!e.isDir) Text("${Fmt.bytes(e.size)} · ${Fmt.dateTime(e.modified)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun TransfersPane(mgr: TransferManager) {
    val items by mgr.items.collectAsStateWithLifecycle()
    val history by mgr.history.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Current", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { mgr.clearFinished() }) { Text("Clear finished") }
            }
        }
        if (items.isEmpty()) item { Text("No transfers in this session.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(items.reversed(), key = { it.state.value.id }) { it -> TransferRow(it, mgr) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                Text("History", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (history.isNotEmpty()) TextButton(onClick = { mgr.clearHistory() }) { Text("Clear") }
            }
        }
        items(history, key = { "h" + it.id + it.finishedAt }) { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(when (r.status) { TransferRecord.DONE -> Icons.Filled.CheckCircle; TransferRecord.FAILED -> Icons.Filled.Error; else -> Icons.Filled.Cancel }, null,
                    tint = when (r.status) { TransferRecord.DONE -> Color(0xFF22C55E); TransferRecord.FAILED -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.outline })
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("${if (r.upload) "↑" else "↓"} ${r.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${r.connectionName} · ${Fmt.bytes(r.transferred)} · ${Fmt.dateTime(r.finishedAt)}${if (r.avgBytesPerSec > 0) " · avg ${Fmt.bytes(r.avgBytesPerSec)}/s" else ""}" +
                        if (r.error.isNotBlank()) "\n${r.error}" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun TransferRow(item: TransferItem, mgr: TransferManager) {
    val r by item.state.collectAsStateWithLifecycle()
    val speed by item.speed.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.medium).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${if (r.upload) "↑ Upload" else "↓ Download"} · ${r.name}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text(r.remotePath, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when (r.status) {
                TransferRecord.RUNNING, TransferRecord.QUEUED -> IconButton(onClick = { mgr.pause(item) }) { Icon(Icons.Filled.Pause, "Pause") }
                TransferRecord.PAUSED, TransferRecord.FAILED -> IconButton(onClick = { mgr.resume(item) }) { Icon(Icons.Filled.PlayArrow, "Resume") }
                else -> {}
            }
            if (r.active || r.status == TransferRecord.PAUSED) IconButton(onClick = { mgr.cancel(item) }) { Icon(Icons.Filled.Cancel, "Cancel") }
        }
        val frac = if (r.size > 0) (r.transferred.toFloat() / r.size).coerceIn(0f, 1f) else 0f
        if (r.status == TransferRecord.QUEUED) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
        val eta = item.etaSeconds
        Text(buildString {
            append(r.status.lowercase().replaceFirstChar { it.uppercase() })
            append(" · ${Fmt.bytes(r.transferred)}${if (r.size > 0) " / ${Fmt.bytes(r.size)} (${(frac * 100).toInt()}%)" else ""}")
            if (r.status == TransferRecord.RUNNING && speed > 0) append(" · ${Fmt.bytes(speed)}/s")
            if (r.status == TransferRecord.RUNNING && eta != null) append(" · ${eta / 60}m ${eta % 60}s left")
            if (r.error.isNotBlank()) append("\n${r.error}")
        }, style = MaterialTheme.typography.labelSmall, color = if (r.status == TransferRecord.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Suppress("unused")
@Composable
private fun Busy() = Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

@Suppress("unused")
@Composable
private fun Outlined(label: String, onClick: () -> Unit) = OutlinedButton(onClick = onClick) { Text(label) }
