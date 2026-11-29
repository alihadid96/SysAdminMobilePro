@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package desk.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import java.awt.datatransfer.DataFlavor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.util.Fmt
import desk.Graph
import desk.files.SftpConnection
import desk.files.SftpNeedsPasswordException
import desk.files.TransferRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI

private val downloads: File get() = File(System.getProperty("user.home"), "Downloads").let { if (it.isDirectory) it else File(System.getProperty("user.home")) }

/**
 * MobaXterm-style SFTP side panel: browses the server of the active SSH tab (or a chosen server).
 * Drop files from Explorer to upload; double-click a file to download and open it.
 */
@Composable
fun SftpSide(activeConn: ConnectionEntity?) {
    val scope = rememberCoroutineScope()
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    var picked by remember { mutableStateOf<ConnectionEntity?>(null) }
    val conn = activeConn?.takeIf { it.type == ConnType.SSH || it.type == ConnType.MOSH } ?: picked
    var sftp by remember { mutableStateOf<SftpConnection?>(null) }
    var dir by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var sel by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var dragOver by remember { mutableStateOf(false) }
    var newDir by remember { mutableStateOf(false) }
    val transfers by Graph.transfers.items.collectAsState()

    suspend fun ls(path: String) {
        val c = sftp ?: return
        busy = true; error = null
        try {
            val (canon, l) = withContext(Dispatchers.IO) {
                val p = c.browser.canonicalize(path.ifBlank { "." })
                p to c.browser.ls(p).filter { it.name != "." && it.name != ".." }.map {
                    RemoteEntry(it.name, it.path, it.isDirectory, it.attributes.size, it.attributes.mtime,
                        Integer.toOctalString(it.attributes.mode.permissionsMask).padStart(4, '0'))
                }.sortedWith(compareByDescending<RemoteEntry> { it.dir }.thenBy { it.name.lowercase() })
            }
            dir = canon; list = l; sel = null
        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
        busy = false
    }

    LaunchedEffect(conn?.id) {
        sftp?.let { Graph.transfers.release(it.connection.id) }
        sftp = null; list = emptyList(); dir = ""; error = null
        val c = conn ?: return@LaunchedEffect
        busy = true
        var pw: String? = null
        while (true) {
            try {
                Graph.vault.ensureUnlockedFor(c.credentialId)
                sftp = Graph.transfers.acquire(c, pw)
                break
            } catch (e: SftpNeedsPasswordException) {
                pw = PasswordBroker.ask("SFTP — ${c.name}", "Password for ${c.username}@${c.host}") ?: run { error = "Not signed in"; busy = false; return@LaunchedEffect }
            } catch (e: Exception) { error = com.sysadminpro.mobile.feature.ssh.SshManager.friendly(e); busy = false; return@LaunchedEffect }
        }
        ls(".")
    }
    DisposableEffect(Unit) { onDispose { sftp?.let { Graph.transfers.release(it.connection.id) } } }
    // refresh after uploads to this folder finish
    val doneCount = transfers.count { it.state.value.status == TransferRecord.DONE && it.state.value.upload }
    LaunchedEffect(doneCount) { if (doneCount > 0 && sftp != null) { delay(300); ls(dir) } }

    fun upload(files: List<File>) {
        val c = conn ?: return
        if (sftp == null || files.isEmpty()) return
        files.forEach { Graph.transfers.upload(c, it, dir) }
        Toasts.show("Uploading ${files.size} item(s) to $dir")
    }

    val uploadRef = rememberUpdatedState<(List<File>) -> Unit> { files -> upload(files) }
    val dropTarget = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragOver = true }
            override fun onExited(event: DragAndDropEvent) { dragOver = false }
            override fun onEnded(event: DragAndDropEvent) { dragOver = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragOver = false
                val t = event.awtTransferable
                if (!t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false
                val files = (t.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>)?.filterIsInstance<File>().orEmpty()
                uploadRef.value(files)
                return files.isNotEmpty()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (activeConn == null || (activeConn.type != ConnType.SSH && activeConn.type != ConnType.MOSH)) {
            Box(Modifier.padding(6.dp)) {
                Picker("Server", conns.filter { it.type == ConnType.SSH }, picked, { it.name }, { picked = it }, Modifier.fillMaxWidth())
            }
        } else Text(activeConn.name, fontSize = 12.sp, color = C.muted, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), maxLines = 1)
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ToolIcon(Icons.Default.ArrowUpward, "Parent folder", enabled = sftp != null) { scope.launch { ls(dir.substringBeforeLast('/', "").ifBlank { "/" }) } }
            ToolIcon(Icons.Default.Home, "Home folder", enabled = sftp != null) { scope.launch { ls(".") } }
            ToolIcon(Icons.Default.Refresh, "Refresh", enabled = sftp != null) { scope.launch { ls(dir) } }
            ToolIcon(Icons.Default.Upload, "Upload files…", enabled = sftp != null) { upload(chooseFile("Upload to $dir", multiple = true)) }
            ToolIcon(Icons.Default.Download, "Download selected", enabled = sftp != null && sel != null) {
                val c = conn; val e = list.firstOrNull { it.path == sel }
                if (c != null && e != null) {
                    if (e.dir) Graph.transfers.downloadDir(c, e.path, File(downloads, e.name)) else Graph.transfers.download(c, e.path, e.size, downloads)
                    Toasts.show("Downloading ${e.name} to ${downloads.absolutePath}")
                }
            }
            ToolIcon(Icons.Default.CreateNewFolder, "New folder", enabled = sftp != null) { newDir = true }
            ToolIcon(Icons.Default.Delete, "Delete selected", enabled = sftp != null && sel != null) {
                val e = list.firstOrNull { it.path == sel } ?: return@ToolIcon
                scope.launch {
                    if (!ConfirmBroker.ask("Delete", "Delete ${e.name} on the server?")) return@launch
                    try { withContext(Dispatchers.IO) { deleteRemote(sftp!!, e.path, e.dir) } } catch (ex: Exception) { error = ex.message }
                    ls(dir)
                }
            }
        }
        var pathText by remember(dir) { mutableStateOf(dir) }
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
            WinTextField(pathText, { pathText = it }, Modifier.fillMaxWidth().onEnter { scope.launch { ls(pathText) } }, mono = true)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        ErrorText(error)
        Box(Modifier.weight(1f).fillMaxWidth().padding(4.dp)
            .border(1.dp, if (dragOver) C.primary else Color.Transparent)
            .dragAndDropTarget(shouldStartDragAndDrop = { true }, target = dropTarget)) {
            if (conn == null) Text("Open an SSH session or choose a server to browse its files.", color = C.muted, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.path }) { e ->
                    ContextMenuArea(items = {
                        listOfNotNull(
                            ContextMenuItem(if (e.dir) "Open folder" else "Open (download and open)") {
                                if (e.dir) scope.launch { ls(e.path) } else conn?.let { openRemote(it, e) }
                            },
                            ContextMenuItem("Download to Downloads") {
                                conn?.let { c -> if (e.dir) Graph.transfers.downloadDir(c, e.path, File(downloads, e.name)) else Graph.transfers.download(c, e.path, e.size, downloads) }
                            },
                            ContextMenuItem("Download to…") {
                                val target = chooseFolder("Download ${e.name} to", downloads)
                                if (target != null) conn?.let { c -> if (e.dir) Graph.transfers.downloadDir(c, e.path, File(target, e.name)) else Graph.transfers.download(c, e.path, e.size, target) }
                            },
                            ContextMenuItem("Copy path") { copyText(e.path) },
                            ContextMenuItem("Delete") {
                                scope.launch {
                                    if (ConfirmBroker.ask("Delete", "Delete ${e.name} on the server?")) {
                                        try { withContext(Dispatchers.IO) { deleteRemote(sftp!!, e.path, e.dir) } } catch (ex: Exception) { error = ex.message }
                                        ls(dir)
                                    }
                                }
                            },
                        )
                    }) {
                        ListRow(sel == e.path, onClick = { sel = e.path }, onDoubleClick = { if (e.dir) scope.launch { ls(e.path) } else conn?.let { openRemote(it, e) } }) {
                            Icon(if (e.dir) Icons.Default.Folder else Icons.Default.Description, null, Modifier.size(16.dp),
                                tint = if (e.dir) Color(0xFFE5A50A) else C.muted)
                            Spacer(Modifier.width(6.dp))
                            Text(e.name, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
                            if (!e.dir) Text(Fmt.bytes(e.size), fontSize = 11.sp, color = C.muted)
                        }
                    }
                }
            }
        }
        // compact transfer list
        val recent = transfers.takeLast(4).reversed()
        if (recent.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
            Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                recent.forEach { t ->
                    val r by t.state.collectAsState()
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (r.upload) Icons.Default.Upload else Icons.Default.Download, null, Modifier.size(13.dp), tint = C.muted)
                            Spacer(Modifier.width(4.dp))
                            Text(r.name, fontSize = 11.sp, maxLines = 1, modifier = Modifier.weight(1f))
                            Text(if (r.status == TransferRecord.RUNNING && r.size > 0) "${r.transferred * 100 / r.size}%" else r.status.lowercase(), fontSize = 11.sp,
                                color = if (r.status == TransferRecord.FAILED) C.bad else C.muted)
                        }
                        if (r.status == TransferRecord.RUNNING && r.size > 0) LinearProgressIndicator(progress = { (r.transferred.toFloat() / r.size).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(3.dp))
                    }
                }
            }
        }
        Text("Drop files here to upload", fontSize = 11.sp, color = C.muted, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp))
    }

    if (newDir) {
        var v by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { newDir = false }, windowTitle = "New folder", title = { Text("New folder in $dir") }, text = { Field(v, { v = it }, "Folder name", Modifier.width(320.dp)) },
            confirmButton = { Button(enabled = v.isNotBlank(), onClick = {
                newDir = false
                scope.launch {
                    try { withContext(Dispatchers.IO) { sftp?.browser?.mkdir("${dir.trimEnd('/')}/${v.trim()}") } } catch (e: Exception) { error = e.message }
                    ls(dir)
                }
            }) { Text("Create") } }, dismissButton = { OutlinedButton(onClick = { newDir = false }) { Text("Cancel") } })
    }
}

/** Downloads a remote file to a temp folder and opens it with its Windows default app. */
private fun openRemote(c: ConnectionEntity, e: RemoteEntry) {
    val dir = File(System.getProperty("java.io.tmpdir"), "SysAdminPro-open/${c.id}").apply { mkdirs() }
    File(dir, e.name).delete()
    Graph.transfers.download(c, e.path, e.size, dir)
    Toasts.show("Opening ${e.name}…")
    Thread {
        val f = File(dir, e.name)
        repeat(600) {
            val item = Graph.transfers.items.value.lastOrNull { it.state.value.localPath == f.absolutePath || it.state.value.localPath == f.path }
            val st = item?.state?.value?.status
            if (st == TransferRecord.DONE) { Graph.files.open(f); return@Thread }
            if (st == TransferRecord.FAILED || st == TransferRecord.CANCELLED) return@Thread
            Thread.sleep(200)
        }
    }.apply { isDaemon = true }.start()
}

private fun Modifier.onEnter(action: () -> Unit): Modifier =
    onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { action(); true } else false }
