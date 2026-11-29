package desk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.*
import com.sysadminpro.mobile.core.security.VaultLockedException
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.network.NetTools
import com.sysadminpro.mobile.feature.terminal.TermThemes
import desk.Graph
import desk.rdp.Rdp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Opens a saved profile in the right place: terminal tab, VNC tab or the Windows Remote Desktop client. */
object Launcher {
    suspend fun open(c: ConnectionEntity) {
        try {
            if (!Graph.vault.ensureUnlockedFor(c.credentialId)) { Toasts.show("Vault is locked — connection cancelled"); return }
            when (c.type) {
                ConnType.SSH, ConnType.MOSH, ConnType.TELNET -> {
                    val s = Graph.ssh.open(c)
                    Nav.activeSession.value = s.id; Nav.go(Screen.SESSIONS)
                }
                ConnType.VNC -> {
                    val s = Graph.vnc.open(c, null)
                    Nav.activeSession.value = s.id; Nav.go(Screen.SESSIONS)
                }
                ConnType.RDP -> {
                    val msg = try { Rdp.launch(c) } catch (e: Rdp.NeedsPassword) {
                        val pw = PasswordBroker.ask("Sign in to ${c.name}", "Password for ${c.username.ifBlank { "the account" }} on ${c.host}") ?: return
                        Rdp.launch(c, pw)
                    }
                    Toasts.show(msg)
                }
            }
        } catch (e: VaultLockedException) { Toasts.show("Unlock the vault to use the saved credential")
        } catch (e: Exception) { Toasts.show(e.message ?: e.javaClass.simpleName) }
    }
}

suspend fun ensureDefaultFolder(): Long {
    val all = Graph.db.folders().all()
    return all.firstOrNull()?.id ?: Graph.folders.save(FolderEntity(name = "My servers", description = "Default folder"))
}

private val typeColor = mapOf(ConnType.SSH to C.primary, ConnType.MOSH to Color(0xFFA78BFA), ConnType.TELNET to C.warn, ConnType.RDP to C.info, ConnType.VNC to C.ok)

@Composable
fun ConnectionsScreen() {
    val scope = rememberCoroutineScope()
    val folders by Graph.db.folders().observeAll().collectAsState(emptyList())
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    var folderSel by remember { mutableStateOf<Long?>(null) } // null = all, -1 = favourites
    var query by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf("ALL") }
    var editing by remember { mutableStateOf<ConnectionEntity?>(null) }
    var editFolder by remember { mutableStateOf<FolderEntity?>(null) }
    var checking by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { ensureDefaultFolder() }

    val shown = conns.filter { c ->
        (folderSel == null || (folderSel == -1L && c.favorite) || c.folderId == folderSel) &&
            (typeFilter == "ALL" || c.type == typeFilter) &&
            (query.isBlank() || listOf(c.name, c.host, c.username, c.tags, c.os, c.environment).any { it.contains(query, true) })
    }.sortedWith(compareByDescending<ConnectionEntity> { it.favorite }.thenBy { it.name.lowercase() })

    Page("Connections", "${conns.size} saved profiles in ${folders.size} folders", actions = {
        OutlinedButton(enabled = !checking, onClick = {
            checking = true
            scope.launch {
                coroutineScope {
                    shown.map { c -> async {
                        val r = NetTools.tcpConnect(Fmt.cleanHost(c.host), c.port, 3000)
                        Graph.db.connections().updateStatus(c.id, if (r.open) "ONLINE" else "OFFLINE", System.currentTimeMillis(), if (r.open) r.timeMs else null)
                    } }.awaitAll()
                }
                checking = false
            }
        }) { Text(if (checking) "Checking…" else "Check status") }
        Button(onClick = {
            scope.launch {
                val fid = folderSel?.takeIf { it > 0 } ?: ensureDefaultFolder()
                val d = Graph.settings.value
                editing = ConnectionEntity(folderId = fid, type = ConnType.SSH, name = "", host = "", port = 22, termFontSize = d.termFontSize, termTheme = d.termTheme)
            }
        }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("New connection") }
    }) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Panel(Modifier.width(250.dp).fillMaxHeight(), title = "Folders", trailing = {
                IconButton(onClick = { editFolder = FolderEntity(name = "", parentId = folderSel?.takeIf { it > 0 }) }) { Icon(Icons.Default.CreateNewFolder, "New folder") }
            }) {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    item { FolderRow("All connections", conns.size, folderSel == null, 0) { folderSel = null } }
                    item { FolderRow("★ Favourites", conns.count { it.favorite }, folderSel == -1L, 0) { folderSel = -1L } }
                    item { HorizontalDivider(Modifier.padding(vertical = 6.dp)) }
                    val tree = flattenTree(folders)
                    items(tree, key = { it.first.id }) { (f, depth) ->
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            FolderRow(f.name, conns.count { it.folderId == f.id }, folderSel == f.id, depth, color = Color(f.color.toInt()), onMenu = { menu = true }) { folderSel = f.id }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; editFolder = f })
                                DropdownMenuItem(text = { Text("New subfolder") }, onClick = { menu = false; editFolder = FolderEntity(name = "", parentId = f.id) })
                                DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; scope.launch { Graph.folders.duplicate(f.id) } })
                                DropdownMenuItem(text = { Text(if (f.favorite) "Remove favourite" else "Mark favourite") }, onClick = { menu = false; scope.launch { Graph.folders.toggleFavorite(f) } })
                                DropdownMenuItem(text = { Text("Delete folder…", color = C.bad) }, onClick = {
                                    menu = false
                                    scope.launch {
                                        if (ConfirmBroker.ask("Delete folder", "Delete '${f.name}', its subfolders and every connection, note and report inside it?")) {
                                            Graph.folders.delete(f.id); if (folderSel == f.id) folderSel = null
                                        }
                                    }
                                })
                            }
                        }
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(query, { query = it }, placeholder = { Text("Search name, host, user, tag…") }, singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, null) }, modifier = Modifier.width(340.dp))
                    Choice(listOf("ALL") + ConnType.ALL, typeFilter, { typeFilter = it }) { if (it == "ALL") "All" else ConnType.label(it) }
                }
                Spacer(Modifier.height(10.dp))
                if (shown.isEmpty()) Empty(if (conns.isEmpty()) "No connections yet — click “New connection” to add a server." else "No connections match the filter.")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shown, key = { it.id }) { c -> ConnectionRow(c, folders.firstOrNull { it.id == c.folderId }?.name, onEdit = { editing = c }) }
                }
            }
        }
    }
    editing?.let { c -> ConnectionEditor(c, folders, onDone = { editing = null }) }
    editFolder?.let { f -> FolderEditor(f, folders, onDone = { editFolder = null }) }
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

@Composable
private fun FolderRow(name: String, count: Int, selected: Boolean, depth: Int, color: Color? = null, onMenu: (() -> Unit)? = null, onClick: () -> Unit) {
    Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(start = (8 + depth * 14).dp, end = 2.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (color != null) { Icon(Icons.Default.Folder, null, tint = color, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
            Text(name, Modifier.weight(1f), maxLines = 1, fontSize = 14.sp)
            Text("$count", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            if (onMenu != null) IconButton(onClick = onMenu, modifier = Modifier.size(26.dp)) { Icon(Icons.Default.MoreVert, "Folder actions", Modifier.size(16.dp)) }
        }
    }
}

@Composable
private fun ConnectionRow(c: ConnectionEntity, folder: String?, onEdit: () -> Unit) {
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(statusColor(c.lastStatus))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (c.favorite) Text("★", color = C.warn)
                    Text(c.name, fontWeight = FontWeight.SemiBold)
                    Badge(ConnType.label(c.type), typeColor[c.type] ?: C.muted)
                    if (c.environment.isNotBlank()) Badge(c.environment, C.muted)
                }
                Text(buildString {
                    if (c.username.isNotBlank()) append(c.username).append('@')
                    append(c.host).append(':').append(c.port)
                    if (folder != null) append("  ·  ").append(folder)
                    c.lastLatencyMs?.let { append("  ·  ").append(it).append(" ms") }
                    if (c.lastConnectedAt != null) append("  ·  last used ").append(Fmt.ago(c.lastConnectedAt))
                }, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            Button(onClick = { scope.launch { Launcher.open(c) } }) { Text("Connect") }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, "Edit") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    if (c.type == ConnType.SSH) {
                        DropdownMenuItem(text = { Text("Open files (SFTP)") }, onClick = { menu = false; Nav.filesConnection.value = c.id; Nav.go(Screen.FILES) })
                        DropdownMenuItem(text = { Text("Tunnels") }, onClick = { menu = false; Nav.tunnelConnection.value = c.id; Nav.go(Screen.TUNNELS) })
                    }
                    DropdownMenuItem(text = { Text(if (c.favorite) "Remove favourite" else "Mark favourite") }, onClick = { menu = false; scope.launch { Graph.folders.toggleFavorite(c) } })
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; scope.launch { Graph.folders.duplicateConnection(c) } })
                    DropdownMenuItem(text = { Text("Copy host") }, onClick = { menu = false; copyText(c.host) })
                    if (c.type == ConnType.RDP) DropdownMenuItem(text = { Text("Forget Windows sign-in") }, onClick = { menu = false; Rdp.forget(c); Toasts.show("Removed TERMSRV/${c.host} from Credential Manager") })
                    DropdownMenuItem(text = { Text("Delete…", color = C.bad) }, onClick = {
                        menu = false
                        scope.launch { if (ConfirmBroker.ask("Delete connection", "Delete '${c.name}'?")) Graph.folders.deleteConnection(c) }
                    })
                }
            }
        }
    }
}

@Composable
private fun FolderEditor(f: FolderEntity, folders: List<FolderEntity>, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(f.name) }
    var desc by remember { mutableStateOf(f.description) }
    var tags by remember { mutableStateOf(f.tags) }
    var parent by remember { mutableStateOf(f.parentId) }
    var color by remember { mutableStateOf(f.color) }
    val palette = listOf(0xFF22D3EE, 0xFF60A5FA, 0xFF818CF8, 0xFFA78BFA, 0xFF22C55E, 0xFFF59E0B, 0xFFEF4444, 0xFF94A3B8)
    AlertDialog(onDismissRequest = onDone, title = { Text(if (f.id == 0L) "New folder" else "Edit folder") },
        text = {
            Column(Modifier.width(420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, "Name")
                Field(desc, { desc = it }, "Description")
                Field(tags, { tags = it }, "Tags (comma separated)")
                val choices = listOf<FolderEntity?>(null) + folders.filter { it.id != f.id }
                Picker("Parent", choices, folders.firstOrNull { it.id == parent }, { it?.name ?: "(top level)" }, { parent = it?.id }, Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    palette.forEach { p ->
                        Box(Modifier.size(26.dp).clickable { color = p }, contentAlignment = Alignment.Center) {
                            Dot(Color(p.toInt()), if (color == p) 24 else 18)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = {
                scope.launch {
                    Graph.folders.save(f.copy(name = name.trim(), description = desc, tags = tags, parentId = parent, color = color, updatedAt = System.currentTimeMillis()))
                    onDone()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } })
}

@Composable
fun ConnectionEditor(initial: ConnectionEntity, folders: List<FolderEntity>, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val creds by Graph.db.credentials().observeAll().collectAsState(emptyList())
    var c by remember { mutableStateOf(initial) }
    var ex by remember { mutableStateOf(ConnExtras.of(initial)) }
    var secret by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val isShell = c.type in ConnType.SHELL

    AlertDialog(onDismissRequest = onDone, title = { Text(if (initial.id == 0L) "New connection" else "Edit ${initial.name}") },
        text = {
            Column(Modifier.width(640.dp).heightIn(max = 620.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(ConnType.ALL, c.type, { t ->
                    c = c.copy(type = t, port = if (c.port == ConnType.defaultPort(c.type)) ConnType.defaultPort(t) else c.port,
                        authType = if (t == ConnType.TELNET) AuthType.NONE else if (c.authType == AuthType.NONE && t != ConnType.VNC) AuthType.PASSWORD else c.authType)
                }) { ConnType.label(it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(c.name, { c = c.copy(name = it) }, "Name", Modifier.weight(1f))
                    Picker("Folder", folders, folders.firstOrNull { it.id == c.folderId }, { it.name }, { c = c.copy(folderId = it.id) }, Modifier.weight(1f).padding(top = 8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(c.host, { c = c.copy(host = it.trim()) }, "Host or IP", Modifier.weight(3f))
                    IntField(c.port, { c = c.copy(port = it) }, "Port", Modifier.weight(1f))
                }
                if (c.type != ConnType.TELNET) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (c.type != ConnType.VNC) Field(c.username, { c = c.copy(username = it) }, "Username", Modifier.weight(1f))
                        if (c.type == ConnType.RDP) Field(c.domain, { c = c.copy(domain = it) }, "Domain (optional)", Modifier.weight(1f))
                    }
                    val authOptions = when (c.type) { ConnType.SSH, ConnType.MOSH -> listOf(AuthType.PASSWORD, AuthType.KEY); else -> listOf(AuthType.PASSWORD, AuthType.NONE) }
                    Choice(authOptions, c.authType, { c = c.copy(authType = it) }) { when (it) { AuthType.KEY -> "Private key"; AuthType.NONE -> "No password"; else -> "Password" } }
                    if (c.authType != AuthType.NONE) {
                        Picker("Vault credential", listOf<CredentialEntity?>(null) + creds, creds.firstOrNull { it.id == c.credentialId },
                            { it?.let { k -> "${k.name} (${k.type.lowercase()})" } ?: "None — ask when connecting" }, { c = c.copy(credentialId = it?.id) }, Modifier.fillMaxWidth())
                        if (c.authType == AuthType.KEY) {
                            Field(secret, { secret = it }, "Or paste a new private key (OpenSSH / PEM)", singleLine = false, minLines = 3)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { chooseFile("Choose private key").firstOrNull()?.let { secret = runCatching { it.readText() }.getOrDefault("") } }) { Text("Load key file…") }
                                Field(passphrase, { passphrase = it }, "Key passphrase (optional)", Modifier.weight(1f), password = true)
                            }
                        } else Field(secret, { secret = it }, if (c.credentialId == null) "Or enter a password to save in the vault" else "New password (leave empty to keep)", password = true)
                    }
                }
                HorizontalDivider()
                when (c.type) {
                    ConnType.SSH, ConnType.MOSH, ConnType.TELNET -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IntField(c.timeoutSec, { c = c.copy(timeoutSec = it) }, "Timeout (s)", Modifier.weight(1f))
                            IntField(c.keepAliveSec, { c = c.copy(keepAliveSec = it) }, "Keep-alive (s)", Modifier.weight(1f))
                            IntField(c.termFontSize, { c = c.copy(termFontSize = it) }, "Font size", Modifier.weight(1f))
                        }
                        Picker("Terminal theme", TermThemes.all.map { it.name }, c.termTheme, { it }, { c = c.copy(termTheme = it) }, Modifier.fillMaxWidth())
                        Toggle("Save session logs", c.loggingEnabled, { c = c.copy(loggingEnabled = it) })
                        if (c.type == ConnType.MOSH) {
                            Field(ex.moshCommand, { ex = ex.copy(moshCommand = it) }, "mosh-server command", placeholder = "mosh-server new -s -c 256 -l LANG=en_US.UTF-8")
                            Field(ex.moshPorts, { ex = ex.copy(moshPorts = it) }, "UDP port range", placeholder = "60000:61000")
                        }
                        if (c.type == ConnType.TELNET) {
                            Field(ex.telnetTermType, { ex = ex.copy(telnetTermType = it) }, "Terminal type")
                            Text("Telnet is unencrypted — use it only on trusted networks or for legacy devices.", color = C.warn, fontSize = 12.sp)
                        }
                    }
                    ConnType.RDP -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IntField(c.rdpWidth, { c = c.copy(rdpWidth = it) }, "Width (0 = full screen)", Modifier.weight(1f))
                            IntField(c.rdpHeight, { c = c.copy(rdpHeight = it) }, "Height", Modifier.weight(1f))
                        }
                        Text("Security", fontSize = 13.sp)
                        Choice(listOf("any", "nla", "tls", "rdp"), c.rdpSecurity, { c = c.copy(rdpSecurity = it) }) { it.uppercase() }
                        Text("Colour depth", fontSize = 13.sp)
                        Choice(listOf("16", "24", "32"), c.rdpColorDepth.toString(), { c = c.copy(rdpColorDepth = it.toInt()) }) { "$it-bit" }
                        Toggle("Connect even if the certificate is not trusted", c.rdpIgnoreCert, { c = c.copy(rdpIgnoreCert = it) })
                        Text("Opens in the Windows Remote Desktop client (mstsc). The saved password is passed to Windows Credential Manager for this host.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ConnType.VNC -> {
                        Text("Scaling", fontSize = 13.sp)
                        Choice(listOf("fit", "fill", "1:1"), ex.vncScale, { ex = ex.copy(vncScale = it) })
                        Toggle("View only", ex.vncViewOnly, { ex = ex.copy(vncViewOnly = it) })
                        Toggle("Shared session (do not disconnect other viewers)", ex.vncShared, { ex = ex.copy(vncShared = it) })
                    }
                }
                Toggle("Reconnect automatically if the connection drops", ex.autoReconnect, { ex = ex.copy(autoReconnect = it) })
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(c.os, { c = c.copy(os = it) }, "OS", Modifier.weight(1f))
                    Field(c.environment, { c = c.copy(environment = it) }, "Environment (prod, test…)", Modifier.weight(1f))
                }
                Field(c.tags, { c = c.copy(tags = it) }, "Tags (comma separated)")
                Field(c.notes, { c = c.copy(notes = it) }, "Notes", singleLine = false, minLines = 2)
                ErrorText(error)
                if (!isShell && c.type != ConnType.RDP && c.type != ConnType.VNC) Spacer(Modifier.height(0.dp))
            }
        },
        confirmButton = {
            Button(enabled = c.name.isNotBlank() && c.host.isNotBlank() && c.port in 1..65535, onClick = {
                scope.launch {
                    try {
                        var conn = c.copy(extraJson = ConnExtras.encode(ex))
                        if (secret.isNotEmpty()) {
                            if (!Graph.vault.isUnlocked() && !Graph.vault.unlock()) throw VaultLockedException()
                            val type = when { conn.authType == AuthType.KEY -> "PRIVATE_KEY"; conn.type == ConnType.RDP -> "RDP"; else -> "PASSWORD" }
                            val existing = conn.credentialId?.let { Graph.vault.get(it) }
                            val id = if (existing != null && existing.type == type) Graph.vault.save(existing, secret, if (passphrase.isNotEmpty()) passphrase else null)
                            else Graph.vault.save(CredentialEntity(name = "${conn.name} credential", type = type, username = conn.username), secret, passphrase)
                            conn = conn.copy(credentialId = id)
                        }
                        Graph.folders.saveConnection(conn)
                        onDone()
                    } catch (e: VaultLockedException) { error = "Unlock the vault to save the password"
                    } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } })
}
