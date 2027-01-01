@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
)

package desk.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.DragAndDropTransferable
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.sysadminpro.mobile.core.db.*
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.terminal.TermThemes
import desk.Graph
import desk.rdp.Rdp
import kotlinx.coroutines.launch

/** Opens a saved session: terminal tab, VNC tab or the Windows Remote Desktop client. */
object Launcher {
    suspend fun open(c: ConnectionEntity) {
        try {
            Graph.vault.ensureUnlockedFor(c.credentialId)
            when (c.type) {
                ConnType.SSH, ConnType.MOSH, ConnType.TELNET -> { val s = Graph.ssh.open(c); Tabs.show("ssh:${s.id}") }
                ConnType.VNC -> { val s = Graph.vnc.open(c, null); Tabs.show("vnc:${s.id}") }
                ConnType.RDP -> {
                    val msg = try { Rdp.launch(c) } catch (e: Rdp.NeedsPassword) {
                        val pw = PasswordBroker.ask("Sign in to ${c.name}", "Password for ${c.username.ifBlank { "the account" }} on ${c.host}") ?: return
                        Rdp.launch(c, pw)
                    }
                    Toasts.show(msg)
                }
            }
        } catch (e: Exception) { Toasts.show(e.message ?: e.javaClass.simpleName) }
    }
}

suspend fun ensureDefaultFolder(): Long {
    val all = Graph.db.folders().all()
    return all.firstOrNull()?.id ?: Graph.folders.save(FolderEntity(name = "User sessions", description = "Default folder"))
}

fun flattenTree(all: List<FolderEntity>): List<Pair<FolderEntity, Int>> {
    val out = mutableListOf<Pair<FolderEntity, Int>>()
    val ids = all.map { it.id }.toSet()
    fun walk(parent: Long?, depth: Int) {
        all.filter { (if (parent == null) it.parentId == null || it.parentId !in ids else it.parentId == parent) }
            .sortedWith(compareByDescending<FolderEntity> { it.favorite }.thenBy { it.name.lowercase() })
            .forEach { f -> out += f to depth; if (depth < 12) walk(f.id, depth + 1) }
    }
    walk(null, 0)
    return out
}

fun typeIcon(t: String): ImageVector = when (t) {
    ConnType.SSH -> Icons.Default.Terminal; ConnType.MOSH -> Icons.Default.Wifi; ConnType.TELNET -> Icons.Default.Lan
    ConnType.RDP -> Icons.Default.DesktopWindows; ConnType.VNC -> Icons.Default.ScreenShare; else -> Icons.Default.Computer
}

fun typeColor(t: String): Color = when (t) {
    ConnType.SSH -> Color(0xFF0E7490); ConnType.MOSH -> Color(0xFF7C3AED); ConnType.TELNET -> Color(0xFFB45309)
    ConnType.RDP -> Color(0xFF2563EB); ConnType.VNC -> Color(0xFF15803D); else -> Color(0xFF6B7280)
}

fun newSession(folderId: Long, type: String = ConnType.SSH): ConnectionEntity {
    val d = Graph.settings.value
    return ConnectionEntity(folderId = folderId, type = type, name = "", host = "", port = ConnType.defaultPort(type),
        termFontSize = d.termFontSize, termTheme = d.termTheme)
}

/** Left sidebar: folders and saved sessions (double-click to connect, right-click for actions). */
@Composable
fun SessionTree() {
    val scope = rememberCoroutineScope()
    val folders by Graph.db.folders().observeAll().collectAsState(emptyList())
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    var query by remember { mutableStateOf("") }
    val collapsed = remember { mutableStateMapOf<Long, Boolean>() }
    var sel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { ensureDefaultFolder() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            WinTextField(query, { query = it }, Modifier.weight(1f), placeholder = "Find session…",
                leading = { Icon(Icons.Default.Search, null, Modifier.size(15.dp), tint = C.muted) })
            ToolIcon(Icons.Default.AddBox, "New session") { scope.launch { Nav.editSession.value = newSession(ensureDefaultFolder()) } }
            ToolIcon(Icons.Default.CreateNewFolder, "New folder") { Nav.editFolder.value = FolderEntity(name = "") }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
        LazyColumn(Modifier.fillMaxSize().padding(vertical = 4.dp)) {
            if (query.isNotBlank()) {
                val hits = conns.filter { c -> listOf(c.name, c.host, c.username, c.tags).any { it.contains(query, true) } }
                if (hits.isEmpty()) item { Text("No match", color = C.muted, fontSize = 12.sp, modifier = Modifier.padding(10.dp)) }
                items(hits, key = { "c${it.id}" }) { c -> SessionRow(c, 0, sel == "c${c.id}", folders) { sel = "c${c.id}" } }
            } else {
                val tree = flattenTree(folders)
                val hidden = HashSet<Long>()
                tree.forEach { (f, _) -> if (f.parentId != null && (f.parentId in hidden || collapsed[f.parentId] == true)) hidden += f.id }
                tree.filter { it.first.id !in hidden }.forEach { (f, depth) ->
                    item(key = "f${f.id}") {
                        val open = collapsed[f.id] != true
                        ContextMenuArea(items = {
                            listOf(
                                ContextMenuItem("New session in this folder") { laterOnUi { Nav.editSession.value = newSession(f.id) } },
                                ContextMenuItem("New subfolder") { laterOnUi { Nav.editFolder.value = FolderEntity(name = "", parentId = f.id) } },
                                ContextMenuItem("Connect all sessions") { scope.launch { conns.filter { it.folderId == f.id }.forEach { Launcher.open(it) } } },
                                ContextMenuItem("Edit folder…") { laterOnUi { Nav.editFolder.value = f } },
                                ContextMenuItem("Duplicate folder") { scope.launch { Graph.folders.duplicate(f.id) } },
                                ContextMenuItem("Delete folder…") {
                                    scope.launch { if (ConfirmBroker.ask("Delete folder", "Delete '${f.name}', its subfolders and every session in it?")) Graph.folders.delete(f.id) }
                                },
                            )
                        }) {
                            var dropOver by remember(f.id) { mutableStateOf(false) }
                            val dropTarget = remember(f.id) {
                                sessionDropTarget(f.id, { dropOver = true }, { dropOver = false }) { id ->
                                    scope.launch {
                                        val conn = Graph.db.connections().get(id) ?: return@launch
                                        if (conn.folderId != f.id) Graph.folders.moveConnection(conn, f.id)
                                    }
                                }
                            }
                            ListRow(
                                sel == "f${f.id}",
                                Modifier.padding(start = (depth * 14).dp)
                                    .background(if (dropOver) C.primary.copy(alpha = 0.18f) else Color.Transparent)
                                    .dragAndDropTarget(shouldStartDragAndDrop = ::isSessionDrag, target = dropTarget),
                                onClick = { sel = "f${f.id}"; collapsed[f.id] = open },
                                onDoubleClick = { collapsed[f.id] = open }) {
                                Icon(if (open) Icons.Default.ExpandMore else Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = C.muted)
                                Icon(if (open) Icons.Default.FolderOpen else Icons.Default.Folder, null, Modifier.size(17.dp), tint = Color(0xFFE5A50A))
                                Spacer(Modifier.width(6.dp))
                                Text(f.name, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
                                Text("${conns.count { it.folderId == f.id }}", fontSize = 11.sp, color = C.muted)
                            }
                        }
                    }
                    if (collapsed[f.id] != true) {
                        val list = conns.filter { it.folderId == f.id }.sortedWith(compareByDescending<ConnectionEntity> { it.favorite }.thenBy { it.name.lowercase() })
                        items(list, key = { "c${it.id}" }) { c -> SessionRow(c, depth + 1, sel == "c${c.id}", folders) { sel = "c${c.id}" } }
                    }
                }
                if (conns.isEmpty()) item {
                    Column(Modifier.padding(12.dp)) {
                        Text("No saved sessions yet.", color = C.muted, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(onClick = { scope.launch { Nav.editSession.value = newSession(ensureDefaultFolder()) } }) { Text("New session…") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(c: ConnectionEntity, depth: Int, selected: Boolean, folders: List<FolderEntity>, onSelect: () -> Unit) {
    val scope = rememberCoroutineScope()
    ContextMenuArea(items = {
        buildList {
            add(ContextMenuItem("Execute session") { scope.launch { Launcher.open(c) } })
            add(ContextMenuItem("Edit session…") { laterOnUi { Nav.editSession.value = c } })
            if (c.type == ConnType.SSH) {
                add(ContextMenuItem("Open SFTP browser") { Nav.filesConnection.value = c.id; Nav.go(Screen.FILES) })
                add(ContextMenuItem("SSH tunnels…") { Nav.tunnelConnection.value = c.id; Nav.go(Screen.TUNNELS) })
            }
            add(ContextMenuItem(if (c.favorite) "Remove from favourites" else "Add to favourites") { scope.launch { Graph.folders.toggleFavorite(c) } })
            add(ContextMenuItem("Duplicate session") { scope.launch { Graph.folders.duplicateConnection(c) } })
            add(ContextMenuItem("Copy host name") { copyText(c.host) })
            if (c.type == ConnType.RDP) add(ContextMenuItem("Forget Windows sign-in") { Rdp.forget(c); Toasts.show("Removed TERMSRV/${c.host} from Credential Manager") })
            add(ContextMenuItem("Delete session…") { scope.launch { if (ConfirmBroker.ask("Delete session", "Delete '${c.name}'?")) Graph.folders.deleteConnection(c) } })
        }
    }) {
        Tip("${ConnType.label(c.type)}  ${if (c.username.isNotBlank()) c.username + "@" else ""}${c.host}:${c.port}" +
            (c.lastConnectedAt?.let { "\nLast used ${Fmt.ago(it)}" } ?: "") + (folders.firstOrNull { it.id == c.folderId }?.let { "\nFolder: ${it.name}" } ?: "") + "\n(double-click to connect, drag to move)") {
            ListRow(
                selected,
                Modifier.padding(start = (depth * 14 + 6).dp)
                    .dragAndDropSource(drawDragDecoration = {}) {
                        detectTapGestures(onLongPress = { startTransfer(sessionDragData(c.id, c.name)) })
                    },
                onClick = onSelect,
                onDoubleClick = { scope.launch { Launcher.open(c) } }) {
                Icon(typeIcon(c.type), null, Modifier.size(16.dp), tint = typeColor(c.type))
                Spacer(Modifier.width(6.dp))
                Text((if (c.favorite) "★ " else "") + c.name, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
                if (c.lastStatus != "UNKNOWN") Dot(statusColor(c.lastStatus), 7)
            }
        }
    }
}

@Composable
fun FolderEditor(f: FolderEntity, folders: List<FolderEntity>, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    // Key state to the folder identity so editing a different folder re-initializes cleanly.
    var name by remember(f.id) { mutableStateOf(f.name) }
    var desc by remember(f.id) { mutableStateOf(f.description) }
    var parent by remember(f.id) { mutableStateOf(f.parentId) }
    var error by remember(f.id) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        windowTitle = if (f.id == 0L) "New folder" else "Folder properties",
        title = { Text(if (f.id == 0L) "New folder" else "Edit folder") },
        width = 440, height = 320,
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, "Folder name")
                Field(desc, { desc = it }, "Description")
                val choices = listOf<FolderEntity?>(null) + folders.filter { it.id != f.id }
                Text("Parent folder", fontSize = 12.sp, color = C.muted)
                Picker("", choices, choices.firstOrNull { it?.id == parent }, { it?.name ?: "(top level)" }, { parent = it?.id }, Modifier.fillMaxWidth())
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = {
                scope.launch {
                    try {
                        Graph.folders.save(f.copy(name = name.trim(), description = desc, parentId = parent, updatedAt = System.currentTimeMillis()))
                        onDone()
                    } catch (e: Throwable) { error = e.message ?: e.javaClass.simpleName }
                }
            }) { Text("OK") }
        },
        dismissButton = { OutlinedButton(onClick = onDone) { Text("Cancel") } })
}

/** MobaXterm-style session settings window. */
@Composable
fun SessionEditor(initial: ConnectionEntity, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val folders by Graph.db.folders().observeAll().collectAsState(emptyList())
    val creds by Graph.db.credentials().observeAll().collectAsState(emptyList())
    var c by remember { mutableStateOf(initial) }
    var ex by remember { mutableStateOf(ConnExtras.of(initial)) }
    var secret by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableStateOf(0) }
    val isShell = c.type in ConnType.SHELL
    val tabs = if (isShell) listOf("Authentication", "Terminal settings", "Network settings", "Bookmark settings")
    else listOf("Authentication", "Display settings", "Bookmark settings")

    fun save() {
        scope.launch {
            try {
                var conn = c.copy(name = c.name.ifBlank { c.host }, extraJson = ConnExtras.encode(ex))
                if (secret.isNotEmpty()) {
                    if (!Graph.vault.isUnlocked()) Graph.vault.unlock()
                    val type = when { conn.authType == AuthType.KEY -> "PRIVATE_KEY"; conn.type == ConnType.RDP -> "RDP"; else -> "PASSWORD" }
                    val existing = conn.credentialId?.let { Graph.vault.get(it) }
                    val id = if (existing != null && existing.type == type) Graph.vault.save(existing.copy(requireAuth = false), secret, if (passphrase.isNotEmpty()) passphrase else null)
                    else Graph.vault.save(CredentialEntity(name = "${conn.name} credential", type = type, username = conn.username, requireAuth = false), secret, passphrase)
                    conn = conn.copy(credentialId = id)
                }
                Graph.folders.saveConnection(conn)
                onDone()
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
        }
    }

    DialogWindow(onCloseRequest = onDone, title = if (initial.id == 0L) "Session settings" else "Session settings — ${initial.name}",
        state = rememberDialogState(size = DpSize(800.dp, 640.dp)), resizable = false, icon = painterResource("icon.png")) {
        Column(Modifier.fillMaxSize().background(C.bg)) {
            Row(Modifier.fillMaxWidth().background(C.panel).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ConnType.ALL.forEach { t ->
                    val on = t == c.type
                    Column(Modifier.width(82.dp).clip(RoundedCornerShape(4.dp)).background(if (on) C.selected else Color.Transparent)
                        .border(1.dp, if (on) C.primary else Color.Transparent, RoundedCornerShape(4.dp))
                        .clickable {
                            c = c.copy(type = t, port = if (c.port == ConnType.defaultPort(c.type)) ConnType.defaultPort(t) else c.port,
                                authType = if (t == ConnType.TELNET) AuthType.NONE else if (c.authType == AuthType.NONE && t != ConnType.VNC) AuthType.PASSWORD else c.authType)
                            tab = 0
                        }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(typeIcon(t), null, Modifier.size(30.dp), tint = typeColor(t))
                        Spacer(Modifier.height(3.dp))
                        Text(ConnType.label(t), fontSize = 12.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
            Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Panel(Modifier.fillMaxWidth(), title = "Basic ${ConnType.label(c.type)} settings") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                        Field(c.host, { c = c.copy(host = it.trim()) }, "Remote host *", Modifier.weight(1.4f))
                        if (c.type != ConnType.TELNET && c.type != ConnType.VNC)
                            Field(c.username, { c = c.copy(username = it) }, "Username", Modifier.weight(1f))
                        if (c.type == ConnType.RDP) Field(c.domain, { c = c.copy(domain = it) }, "Domain", Modifier.weight(0.8f))
                        IntField(c.port, { c = c.copy(port = it) }, "Port", Modifier.width(80.dp))
                    }
                }
                Column(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(C.panel).border(1.dp, C.border, RoundedCornerShape(4.dp))) {
                    TabRow(tab) { tabs.forEachIndexed { i, t -> Tab(i == tab, { tab = i }, text = { Text(t) }) } }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (tabs.getOrElse(tab) { tabs[0] }) {
                            "Authentication" -> {
                                if (c.type == ConnType.TELNET) Text("Telnet sends everything unencrypted, including passwords typed at the login prompt. Use it only for legacy devices on trusted networks.", color = C.warn, fontSize = 12.sp)
                                else {
                                    val opts = when (c.type) { ConnType.SSH, ConnType.MOSH -> listOf(AuthType.PASSWORD, AuthType.KEY); else -> listOf(AuthType.PASSWORD, AuthType.NONE) }
                                    Choice(opts, c.authType, { c = c.copy(authType = it) }) { when (it) { AuthType.KEY -> "Private key"; AuthType.NONE -> "No password"; else -> "Password" } }
                                    if (c.authType != AuthType.NONE) {
                                        Text("Saved credential", fontSize = 12.sp, color = C.muted)
                                        Picker("", listOf<CredentialEntity?>(null) + creds, creds.firstOrNull { it.id == c.credentialId },
                                            { it?.let { k -> "${k.name} (${k.type.lowercase().replace('_', ' ')})" } ?: "None — ask when connecting" }, { c = c.copy(credentialId = it?.id) }, Modifier.fillMaxWidth())
                                        if (c.authType == AuthType.KEY) {
                                            Field(secret, { secret = it }, "Private key (OpenSSH / PEM) — paste or load from file", singleLine = false, minLines = 4)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                                                OutlinedButton(onClick = { chooseFile("Use private key").firstOrNull()?.let { secret = runCatching { it.readText() }.getOrDefault("") } }) { Text("Browse…") }
                                                Field(passphrase, { passphrase = it }, "Key passphrase", Modifier.weight(1f), password = true)
                                            }
                                        } else Field(secret, { secret = it }, if (c.credentialId == null) "Password (saved encrypted on this PC)" else "New password (leave empty to keep the saved one)", password = true)
                                    }
                                }
                            }
                            "Terminal settings" -> {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Terminal colour scheme", fontSize = 12.sp, color = C.muted)
                                        Picker("", TermThemes.all.map { it.name }, c.termTheme, { it }, { c = c.copy(termTheme = it) }, Modifier.fillMaxWidth())
                                    }
                                    IntField(c.termFontSize, { c = c.copy(termFontSize = it) }, "Font size", Modifier.width(100.dp))
                                }
                                Toggle("Save session log", c.loggingEnabled, { c = c.copy(loggingEnabled = it) })
                                if (c.type == ConnType.MOSH) {
                                    Field(ex.moshCommand, { ex = ex.copy(moshCommand = it) }, "mosh-server command", placeholder = "mosh-server new -s -c 256 -l LANG=en_US.UTF-8")
                                    Field(ex.moshPorts, { ex = ex.copy(moshPorts = it) }, "UDP port range", placeholder = "60000:61000")
                                }
                                if (c.type == ConnType.TELNET) Field(ex.telnetTermType, { ex = ex.copy(telnetTermType = it) }, "Terminal type")
                            }
                            "Network settings" -> {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    IntField(c.timeoutSec, { c = c.copy(timeoutSec = it) }, "Connection timeout (s)", Modifier.weight(1f))
                                    IntField(c.keepAliveSec, { c = c.copy(keepAliveSec = it) }, "Keep-alive interval (s)", Modifier.weight(1f))
                                }
                                Toggle("Reconnect automatically if the connection drops", ex.autoReconnect, { ex = ex.copy(autoReconnect = it) })
                                if (c.type == ConnType.SSH) Text("Port forwarding for this server is configured in Tools → SSH tunnels.", fontSize = 12.sp, color = C.muted)
                            }
                            "Display settings" -> {
                                if (c.type == ConnType.RDP) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        IntField(c.rdpWidth, { c = c.copy(rdpWidth = it) }, "Width (0 = full screen)", Modifier.weight(1f))
                                        IntField(c.rdpHeight, { c = c.copy(rdpHeight = it) }, "Height", Modifier.weight(1f))
                                    }
                                    Text("Colour depth", fontSize = 12.sp, color = C.muted)
                                    Choice(listOf("16", "24", "32"), c.rdpColorDepth.toString(), { c = c.copy(rdpColorDepth = it.toInt()) }) { "$it-bit" }
                                    Text("Security", fontSize = 12.sp, color = C.muted)
                                    Choice(listOf("any", "nla", "tls", "rdp"), c.rdpSecurity, { c = c.copy(rdpSecurity = it) }) { it.uppercase() }
                                    Toggle("Connect even if the server certificate is not trusted", c.rdpIgnoreCert, { c = c.copy(rdpIgnoreCert = it) })
                                    Text("Remote Desktop opens in the Windows client (mstsc). The saved password is handed to Windows Credential Manager for this host.", fontSize = 12.sp, color = C.muted)
                                } else {
                                    Text("Scaling", fontSize = 12.sp, color = C.muted)
                                    Choice(listOf("fit", "fill", "1:1"), ex.vncScale, { ex = ex.copy(vncScale = it) })
                                    Toggle("View only", ex.vncViewOnly, { ex = ex.copy(vncViewOnly = it) })
                                    Toggle("Shared session (keep other viewers connected)", ex.vncShared, { ex = ex.copy(vncShared = it) })
                                    Toggle("Reconnect automatically if the connection drops", ex.autoReconnect, { ex = ex.copy(autoReconnect = it) })
                                }
                            }
                            else -> {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                                    Field(c.name, { c = c.copy(name = it) }, "Session name", Modifier.weight(1f), placeholder = c.host)
                                    Column(Modifier.weight(1f)) {
                                        Text("Folder", fontSize = 12.sp, color = C.muted)
                                        Picker("", folders, folders.firstOrNull { it.id == c.folderId }, { it.name }, { c = c.copy(folderId = it.id) }, Modifier.fillMaxWidth())
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Field(c.os, { c = c.copy(os = it) }, "Operating system", Modifier.weight(1f))
                                    Field(c.environment, { c = c.copy(environment = it) }, "Environment", Modifier.weight(1f))
                                    Field(c.tags, { c = c.copy(tags = it) }, "Tags", Modifier.weight(1f))
                                }
                                Field(c.notes, { c = c.copy(notes = it) }, "Notes", singleLine = false, minLines = 3)
                                Toggle("Add to favourites", c.favorite, { c = c.copy(favorite = it) })
                            }
                        }
                    }
                }
                ErrorText(error)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
            Row(Modifier.fillMaxWidth().background(C.panel).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                Button(enabled = c.host.isNotBlank() && c.port in 1..65535, onClick = { save() }, modifier = Modifier.width(90.dp)) { Text("OK") }
                OutlinedButton(onClick = onDone, modifier = Modifier.width(90.dp)) { Text("Cancel") }
            }
        }
    }
}

/** Runs [block] on the AWT event thread after the current event has finished — avoids the Compose
 *  Desktop crash where opening a DialogWindow directly from a ContextMenu callback can abort the JVM. */
internal fun laterOnUi(block: () -> Unit) {
    javax.swing.SwingUtilities.invokeLater { try { block() } catch (_: Throwable) {} }
}

/** In-process identifier that tags a drag as "a session is being moved"; the target only accepts drops with this prefix. */
private const val SESSION_DRAG_PREFIX = "sysadminpro:session:"

internal fun sessionDragData(id: Long, name: String): DragAndDropTransferData =
    DragAndDropTransferData(
        transferable = DragAndDropTransferable(StringSelection("$SESSION_DRAG_PREFIX$id/$name")),
        supportedActions = listOf(DragAndDropTransferAction.Move),
    )

internal fun isSessionDrag(event: DragAndDropEvent): Boolean = try {
    val t = event.awtTransferable
    t.isDataFlavorSupported(DataFlavor.stringFlavor) &&
        ((t.getTransferData(DataFlavor.stringFlavor) as? String)?.startsWith(SESSION_DRAG_PREFIX) == true)
} catch (_: Throwable) { false }

internal fun sessionDropTarget(folderId: Long, onEnter: () -> Unit, onExit: () -> Unit, onDropId: (Long) -> Unit): DragAndDropTarget =
    object : DragAndDropTarget {
        override fun onEntered(event: DragAndDropEvent) { onEnter() }
        override fun onExited(event: DragAndDropEvent) { onExit() }
        override fun onEnded(event: DragAndDropEvent) { onExit() }
        override fun onDrop(event: DragAndDropEvent): Boolean {
            onExit()
            return try {
                val s = event.awtTransferable.getTransferData(DataFlavor.stringFlavor) as? String ?: return false
                if (!s.startsWith(SESSION_DRAG_PREFIX)) return false
                val id = s.removePrefix(SESSION_DRAG_PREFIX).substringBefore('/').toLongOrNull() ?: return false
                onDropId(id); true
            } catch (_: Throwable) { false }
        }
    }
