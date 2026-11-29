package desk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.util.Fmt
import desk.Graph
import desk.files.SftpConnection
import desk.files.SftpNeedsPasswordException
import desk.files.TransferItem
import desk.files.TransferRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class RemoteEntry(val name: String, val path: String, val dir: Boolean, val size: Long, val mtime: Long, val perms: String)

@Composable
fun FilesScreen() {
    val scope = rememberCoroutineScope()
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    val sshConns = conns.filter { it.type == ConnType.SSH }
    val wanted by Nav.filesConnection.collectAsState()
    var conn by remember { mutableStateOf<ConnectionEntity?>(null) }
    var sftp by remember { mutableStateOf<SftpConnection?>(null) }
    var remoteDir by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var remoteSel by remember { mutableStateOf(setOf<String>()) }
    var localDir by remember { mutableStateOf(File(System.getProperty("user.home"))) }
    var localSel by remember { mutableStateOf(setOf<String>()) }
    var localTick by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var newDir by remember { mutableStateOf<String?>(null) }
    var rename by remember { mutableStateOf<RemoteEntry?>(null) }

    suspend fun listRemote(path: String) {
        val c = sftp ?: return
        busy = true; error = null
        try {
            val (canon, list) = withContext(Dispatchers.IO) {
                val p = c.browser.canonicalize(path.ifBlank { "." })
                p to c.browser.ls(p).filter { it.name != "." && it.name != ".." }.map {
                    RemoteEntry(it.name, it.path, it.isDirectory, it.attributes.size, it.attributes.mtime,
                        Integer.toOctalString(it.attributes.mode.permissionsMask).padStart(4, '0'))
                }.sortedWith(compareByDescending<RemoteEntry> { it.dir }.thenBy { it.name.lowercase() })
            }
            remoteDir = canon; remote = list; remoteSel = emptySet()
        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
        busy = false
    }

    suspend fun connect(c: ConnectionEntity, password: String? = null) {
        sftp?.let { Graph.transfers.release(it.connection.id) }
        sftp = null; remote = emptyList(); conn = c; error = null; busy = true
        try {
            if (!Graph.vault.ensureUnlockedFor(c.credentialId)) { error = "Vault is locked"; busy = false; return }
            sftp = Graph.transfers.acquire(c, password)
            listRemote(".")
        } catch (e: SftpNeedsPasswordException) {
            busy = false
            val pw = PasswordBroker.ask("Sign in to ${c.name}", "Password for ${c.username}@${c.host}") ?: return
            connect(c, pw)
        } catch (e: Exception) { error = com.sysadminpro.mobile.feature.ssh.SshManager.friendly(e) }
        busy = false
    }

    LaunchedEffect(wanted, conns.size) {
        val id = wanted ?: return@LaunchedEffect
        val c = conns.firstOrNull { it.id == id } ?: return@LaunchedEffect
        // connect in the screen scope: clearing the request below restarts this effect
        scope.launch { connect(c) }
        Nav.filesConnection.value = null
    }
    DisposableEffect(Unit) { onDispose { sftp?.let { Graph.transfers.release(it.connection.id) } } }

    Page("Files", "SFTP file manager — transfers keep running while you use other screens", actions = {
        Picker("Server", sshConns, conn, { it.name }, { c -> scope.launch { connect(c) } }, Modifier.width(300.dp))
    }) {
        ErrorText(error)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // ---------------- Local
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "This PC") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = { localDir.parentFile?.let { localDir = it; localSel = emptySet() } }) { Icon(Icons.Default.ArrowUpward, "Up") }
                    Text(localDir.absolutePath, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    Picker("Drive", File.listRoots().toList(), null, { it.absolutePath }, { localDir = it; localSel = emptySet() }, Modifier.width(100.dp))
                    IconButton(onClick = { localTick++ }) { Icon(Icons.Default.Refresh, "Refresh") }
                    IconButton(onClick = { Graph.files.reveal(localDir) }) { Icon(Icons.Default.OpenInNew, "Open in Explorer") }
                }
                val localFiles = remember(localDir, localTick) {
                    (localDir.listFiles()?.toList() ?: emptyList()).filter { !it.isHidden }
                        .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(localFiles, key = { it.absolutePath }) { f ->
                        FileRow(f.name, f.isDirectory, if (f.isDirectory) "" else Fmt.bytes(f.length()), Fmt.dateTime(f.lastModified()), "",
                            f.absolutePath in localSel,
                            onClick = { localSel = if (f.absolutePath in localSel) localSel - f.absolutePath else localSel + f.absolutePath },
                            onOpen = { if (f.isDirectory) { localDir = f; localSel = emptySet() } else Graph.files.open(f) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = sftp != null && localSel.isNotEmpty(), onClick = {
                        val c = conn ?: return@Button
                        localSel.forEach { Graph.transfers.upload(c, File(it), remoteDir) }
                        localSel = emptySet(); Toasts.show("Upload queued")
                    }) { Icon(Icons.Default.Upload, null); Spacer(Modifier.width(6.dp)); Text("Upload", maxLines = 1) }
                    OutlinedButton(enabled = sftp != null, onClick = {
                        val c = conn ?: return@OutlinedButton
                        chooseFile("Choose files to upload", multiple = true).forEach { Graph.transfers.upload(c, it, remoteDir) }
                    }) { Text("Choose files…", maxLines = 1) }
                }
            }
            // ---------------- Remote
            Panel(Modifier.weight(1f).fillMaxHeight(), title = conn?.let { "${it.name} (${it.host})" } ?: "Server") {
                if (sftp == null) {
                    Empty(if (busy) "Connecting…" else if (sshConns.isEmpty()) "Add an SSH connection first." else "Choose a server above.")
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = { scope.launch { listRemote(remoteDir.substringBeforeLast('/', "").ifBlank { "/" }) } }) { Icon(Icons.Default.ArrowUpward, "Up") }
                        var pathText by remember(remoteDir) { mutableStateOf(remoteDir) }
                        OutlinedTextField(pathText, { pathText = it }, singleLine = true, modifier = Modifier.weight(1f), textStyle = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { scope.launch { listRemote(pathText) } }) { Icon(Icons.Default.ArrowForward, "Go") }
                        IconButton(onClick = { scope.launch { listRemote(remoteDir) } }) { Icon(Icons.Default.Refresh, "Refresh") }
                        IconButton(onClick = { newDir = "" }) { Icon(Icons.Default.CreateNewFolder, "New folder") }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    LazyColumn(Modifier.weight(1f)) {
                        items(remote, key = { it.path }) { e ->
                            FileRow(e.name, e.dir, if (e.dir) "" else Fmt.bytes(e.size), Fmt.dateTime(e.mtime * 1000), e.perms, e.path in remoteSel,
                                onClick = { remoteSel = if (e.path in remoteSel) remoteSel - e.path else remoteSel + e.path },
                                onOpen = { if (e.dir) scope.launch { listRemote(e.path) } else conn?.let { Graph.transfers.download(it, e.path, e.size, localDir) } })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = remoteSel.isNotEmpty(), onClick = {
                            val c = conn ?: return@Button
                            remote.filter { it.path in remoteSel }.forEach { e ->
                                if (e.dir) Graph.transfers.downloadDir(c, e.path, File(localDir, e.name)) else Graph.transfers.download(c, e.path, e.size, localDir)
                            }
                            remoteSel = emptySet(); Toasts.show("Download queued to ${localDir.name}")
                        }) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text("Download", maxLines = 1) }
                        OutlinedButton(enabled = remoteSel.size == 1, onClick = { rename = remote.firstOrNull { it.path in remoteSel } }) { Text("Rename", maxLines = 1, softWrap = false) }
                        OutlinedButton(enabled = remoteSel.isNotEmpty(), onClick = {
                            scope.launch {
                                val sel = remote.filter { it.path in remoteSel }
                                if (!ConfirmBroker.ask("Delete on server", "Delete ${sel.size} item(s) from ${conn?.name}? This cannot be undone.")) return@launch
                                try {
                                    withContext(Dispatchers.IO) { sel.forEach { e -> deleteRemote(sftp!!, e.path, e.dir) } }
                                } catch (ex: Exception) { error = ex.message }
                                listRemote(remoteDir)
                            }
                        }, colors = ButtonDefaults.outlinedButtonColors(contentColor = C.bad)) { Text("Delete", maxLines = 1, softWrap = false) }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        TransfersPanel(Modifier.fillMaxWidth().heightIn(max = 220.dp))
    }

    newDir?.let { name ->
        var v by remember { mutableStateOf(name) }
        AlertDialog(onDismissRequest = { newDir = null }, title = { Text("New folder") }, text = { Field(v, { v = it }, "Folder name") },
            confirmButton = { Button(enabled = v.isNotBlank(), onClick = {
                newDir = null
                scope.launch {
                    try { withContext(Dispatchers.IO) { sftp?.browser?.mkdir("${remoteDir.trimEnd('/')}/${v.trim()}") } } catch (e: Exception) { error = e.message }
                    listRemote(remoteDir)
                }
            }) { Text("Create") } }, dismissButton = { TextButton(onClick = { newDir = null }) { Text("Cancel") } })
    }
    rename?.let { e ->
        var v by remember(e) { mutableStateOf(e.name) }
        AlertDialog(onDismissRequest = { rename = null }, title = { Text("Rename", maxLines = 1, softWrap = false) }, text = { Field(v, { v = it }, "New name") },
            confirmButton = { Button(enabled = v.isNotBlank() && v != e.name, onClick = {
                rename = null
                scope.launch {
                    try { withContext(Dispatchers.IO) { sftp?.browser?.rename(e.path, e.path.substringBeforeLast('/') + "/" + v.trim()) } } catch (ex: Exception) { error = ex.message }
                    listRemote(remoteDir)
                }
            }) { Text("Rename", maxLines = 1, softWrap = false) } }, dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } })
    }
}

internal fun deleteRemote(c: SftpConnection, path: String, dir: Boolean) {
    if (!dir) { c.browser.rm(path); return }
    c.browser.ls(path).filter { it.name != "." && it.name != ".." }.forEach { deleteRemote(c, it.path, it.isDirectory) }
    c.browser.rmdir(path)
}

@Composable
private fun FileRow(name: String, dir: Boolean, size: String, date: String, perms: String, selected: Boolean, onClick: () -> Unit, onOpen: () -> Unit) {
    var last by remember { mutableStateOf(0L) }
    Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, modifier = Modifier.fillMaxWidth().clickable {
        val now = System.currentTimeMillis()
        if (now - last < 400) onOpen() else onClick()
        last = now
    }) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (dir) Icons.Default.Folder else Icons.Default.Description, null, tint = if (dir) C.warn else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(name, Modifier.weight(1f), maxLines = 1, fontSize = 13.sp)
            if (perms.isNotEmpty()) Text(perms, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(44.dp))
            Text(size, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(80.dp))
            Text(date, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(130.dp))
        }
    }
}

@Composable
fun TransfersPanel(modifier: Modifier) {
    val items by Graph.transfers.items.collectAsState()
    Panel(modifier, title = "Transfers (${items.count { it.state.value.active }} active)", trailing = {
        TextButton(onClick = { Graph.transfers.clearFinished() }) { Text("Clear finished") }
    }) {
        if (items.isEmpty()) Text("No transfers yet. Double-click a file to download it, or select files and use Upload / Download.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) { items(items.reversed(), key = { it.state.value.id }) { TransferRow(it) } }
    }
}

@Composable
private fun TransferRow(t: TransferItem) {
    val r by t.state.collectAsState()
    val speed by t.speed.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(if (r.upload) Icons.Default.Upload else Icons.Default.Download, null, Modifier.size(16.dp))
        Column(Modifier.weight(1f)) {
            Text("${r.name}  ·  ${r.connectionName}", fontSize = 13.sp, maxLines = 1)
            val pct = if (r.size > 0) r.transferred.toFloat() / r.size else 0f
            if (r.status == TransferRecord.RUNNING || r.status == TransferRecord.PAUSED) LinearProgressIndicator(progress = { pct.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text(buildString {
                append(r.status.lowercase().replaceFirstChar { it.uppercase() })
                append("  ·  ${Fmt.bytes(r.transferred)} / ${Fmt.bytes(r.size)}")
                if (r.status == TransferRecord.RUNNING && speed > 0) {
                    append("  ·  ${Fmt.bytes(speed)}/s")
                    val eta = (r.size - r.transferred) / speed
                    append("  ·  ${eta / 60}m ${eta % 60}s left")
                }
                if (r.error.isNotBlank()) append("  ·  ${r.error}")
            }, fontSize = 11.sp, color = if (r.status == TransferRecord.FAILED) C.bad else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        when (r.status) {
            TransferRecord.RUNNING, TransferRecord.QUEUED -> {
                TextButton(onClick = { Graph.transfers.pause(t) }) { Text("Pause") }
                TextButton(onClick = { Graph.transfers.cancel(t) }) { Text("Cancel") }
            }
            TransferRecord.PAUSED, TransferRecord.FAILED -> {
                TextButton(onClick = { Graph.transfers.resume(t) }) { Text("Resume") }
                TextButton(onClick = { Graph.transfers.cancel(t) }) { Text("Cancel") }
            }
            TransferRecord.DONE -> if (!r.upload) TextButton(onClick = { Graph.files.reveal(File(r.localPath)) }) { Text("Show") }
        }
    }
}
