@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package desk.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.BuildConfig
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.util.AppPaths
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.ssh.SshState
import kotlinx.coroutines.flow.first
import desk.Graph
import desk.term.LocalShell
import desk.term.LocalShells
import desk.vnc.VncState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.awt.Cursor

object Ui {
    val sidebar = kotlinx.coroutines.flow.MutableStateFlow(true)
    val sideTab = kotlinx.coroutines.flow.MutableStateFlow(0) // 0 sessions, 1 sftp, 2 tools
    fun openLocal(kind: LocalShell.Kind = LocalShell.Kind.POWERSHELL) {
        try { val s = LocalShells.open(kind); Tabs.show("local:${s.id}") } catch (e: Throwable) { Toasts.show("Cannot start ${kind.label}: ${e.message ?: e.javaClass.simpleName}") }
    }
}

@Composable
fun MainShell() {
    val ssh by Graph.ssh.sessions.collectAsState()
    val vnc by Graph.vnc.sessions.collectAsState()
    val locals by LocalShells.list.collectAsState()
    val open by Tabs.open.collectAsState()
    val active by Tabs.active.collectAsState()
    val sidebar by Ui.sidebar.collectAsState()
    val toast by Toasts.message.collectAsState()
    val editSession by Nav.editSession.collectAsState()
    val editFolder by Nav.editFolder.collectAsState()
    val about by Nav.showAbout.collectAsState()
    val folders by Graph.db.folders().observeAll().collectAsState(emptyList())
    LaunchedEffect(toast) { if (toast != null) { delay(4000); Toasts.message.value = null } }
    // drop tabs whose sessions are gone
    LaunchedEffect(ssh, vnc, locals) {
        val live = ssh.map { "ssh:${it.id}" } + vnc.map { "vnc:${it.id}" } + locals.map { "local:${it.id}" }
        open.filter { (it.startsWith("ssh:") || it.startsWith("vnc:") || it.startsWith("local:")) && it !in live }.forEach { Tabs.close(it) }
    }
    val activeConn: ConnectionEntity? = if (active.startsWith("ssh:")) ssh.firstOrNull { "ssh:${it.id}" == active }?.connection else null
    // MobaXterm behaviour: when an SSH tab becomes active the SFTP browser is shown in the sidebar
    // automatically, and we switch back to the session tree when a non-SSH tab takes focus. We wait
    // for the SSH session to finish connecting first, so the SFTP channel doesn't race the terminal
    // shell channel over the same server and trip the connect timeout.
    LaunchedEffect(active) {
        if (active.startsWith("ssh:")) {
            Ui.sidebar.value = true
            val s = ssh.firstOrNull { "ssh:${it.id}" == active }
            if (s != null) {
                try { s.state.first { it is SshState.Connected || it is SshState.Failed || it is SshState.Disconnected } } catch (_: Throwable) {}
            }
            if (Ui.sideTab.value == 0) Ui.sideTab.value = 1
        } else if (active == Tabs.HOME || active.startsWith("local:") || active.startsWith("vnc:") || active.startsWith("tool:")) {
            if (Ui.sideTab.value == 1) Ui.sideTab.value = 0
        }
    }

    Box(Modifier.fillMaxSize().background(C.bg)) {
        Column(Modifier.fillMaxSize()) {
            Toolbar()
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
            Row(Modifier.weight(1f)) {
                SideStrip(sidebar)
                if (sidebar) {
                    var width by remember { mutableStateOf(280.dp) }
                    val density = LocalDensity.current
                    Column(Modifier.width(width).fillMaxHeight().background(C.sidebar)) {
                        val st by Ui.sideTab.collectAsState()
                        when (st) {
                            0 -> SessionTree()
                            1 -> SftpSide(activeConn)
                            else -> ToolsSide()
                        }
                    }
                    Box(Modifier.width(5.dp).fillMaxHeight().background(C.bg).pointerHoverIcon(PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR)))
                        .draggable(rememberDraggableState { d -> width = (width + with(density) { d.toDp() }).coerceIn(180.dp, 600.dp) }, Orientation.Horizontal)) {
                        Box(Modifier.width(1.dp).fillMaxHeight().background(C.border).align(Alignment.Center))
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    TabStrip(open, active)
                    Box(Modifier.weight(1f).fillMaxWidth().background(C.panel)) {
                        when {
                            active == Tabs.HOME -> HomeTab()
                            active.startsWith("ssh:") -> ssh.firstOrNull { "ssh:${it.id}" == active }?.let { key(it.id) { ShellSession(it) } }
                            active.startsWith("vnc:") -> vnc.firstOrNull { "vnc:${it.id}" == active }?.let { key(it.id) { VncSessionView(it) } }
                            active.startsWith("local:") -> locals.firstOrNull { "local:${it.id}" == active }?.let { key(it.id) { LocalShellView(it) } }
                            active.startsWith("tool:") -> ToolTab(runCatching { Screen.valueOf(active.removePrefix("tool:")) }.getOrNull())
                        }
                    }
                }
            }
            StatusBar()
        }
        toast?.let { t ->
            Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 36.dp, end = 16.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF2B2B2B)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(t, color = Color.White, fontSize = 13.sp)
            }
        }
    }
    editSession?.let { c -> key(c.id, c.folderId) { SessionEditor(c) { Nav.editSession.value = null } } }
    editFolder?.let { f -> FolderEditor(f, folders) { Nav.editFolder.value = null } }
    if (about) AboutDialog { Nav.showAbout.value = false }
}

@Composable
private fun Toolbar() {
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().background(C.toolbar).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolbarButton(Icons.Default.AddBox, "Session") { scope.launch { Nav.editSession.value = newSession(ensureDefaultFolder()) } }
        ToolbarButton(Icons.Default.Terminal, "Terminal", tint = Color(0xFF0E7490)) { Ui.openLocal(LocalShell.Kind.POWERSHELL) }
        ToolbarButton(Icons.Default.Dns, "Servers") { Ui.sidebar.value = true; Ui.sideTab.value = 0 }
        ToolbarSep()
        ToolbarButton(Icons.Default.SwapHoriz, "Tunneling", tint = Color(0xFF7C3AED)) { Nav.go(Screen.TUNNELS) }
        ToolbarButton(Icons.Default.NetworkCheck, "Network", tint = Color(0xFF15803D)) { Nav.go(Screen.NETWORK) }
        ToolbarButton(Icons.Default.Radar, "Discovery", tint = Color(0xFF0E7490)) { Nav.go(Screen.DISCOVERY) }
        ToolbarButton(Icons.Default.SettingsEthernet, "SNMP", tint = Color(0xFFB45309)) { Nav.go(Screen.SNMP) }
        ToolbarButton(Icons.Default.Hub, "LLDP", tint = Color(0xFF7C3AED)) { Nav.go(Screen.LLDP) }
        ToolbarButton(Icons.Default.FolderOpen, "SFTP", tint = Color(0xFFE5A50A)) { Nav.go(Screen.FILES) }
        ToolbarButton(Icons.Default.Assessment, "Reports", tint = Color(0xFFDC2626)) { Nav.go(Screen.REPORTS) }
        ToolbarSep()
        ToolbarButton(Icons.Default.Key, "Passwords", tint = Color(0xFFB45309)) { Nav.go(Screen.VAULT) }
        ToolbarButton(Icons.Default.History, "Activity", tint = C.muted) { Nav.go(Screen.ACTIVITY) }
        ToolbarButton(Icons.Default.Backup, "Backup", tint = C.muted) { Nav.go(Screen.BACKUP) }
        ToolbarButton(Icons.Default.Settings, "Settings", tint = C.muted) { Nav.go(Screen.SETTINGS) }
        ToolbarButton(Icons.Default.HelpOutline, "Help", tint = C.muted) { Nav.showAbout.value = true }
    }
}

@Composable
private fun ToolbarSep() = Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(40.dp).background(C.border))

@Composable
private fun SideStrip(open: Boolean) {
    val tab by Ui.sideTab.collectAsState()
    Column(Modifier.width(36.dp).fillMaxHeight().background(C.toolbar).padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(Triple(Icons.Default.Star, "Sessions", 0), Triple(Icons.Default.FolderOpen, "SFTP", 1), Triple(Icons.Default.Build, "Tools", 2)).forEach { (icon, label, i) ->
            val on = open && tab == i
            Tip(label) {
                Box(Modifier.size(30.dp).clip(RoundedCornerShape(4.dp)).background(if (on) C.selected else Color.Transparent)
                    .clickable { if (open && tab == i) Ui.sidebar.value = false else { Ui.sidebar.value = true; Ui.sideTab.value = i } },
                    contentAlignment = Alignment.Center) {
                    Icon(icon, label, Modifier.size(18.dp), tint = if (on) C.primary else C.muted)
                }
            }
        }
    }
    Box(Modifier.width(1.dp).fillMaxHeight().background(C.border))
}

@Composable
private fun ToolsSide() {
    val items = listOf(
        "Network" to listOf("Ping", "Traceroute", "MTR", "DNS", "Port test", "HTTP", "SSL/TLS", "IP info", "Subnet", "History"),
        "Discovery" to listOf("Network discovery", "SNMP toolkit", "LLDP neighbours"),
        "Remote" to listOf("SSH tunnels", "SFTP browser"),
        "Local terminals" to LocalShell.available().map { it.label },
        "Data" to listOf("Reports", "Passwords", "Activity log", "Backup & restore"),
    )
    LazyColumn(Modifier.fillMaxSize().padding(vertical = 6.dp)) {
        items.forEach { (group, list) ->
            item { Text(group.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = C.muted, modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 2.dp)) }
            items(list) { t ->
                ListRow(false, onClick = {
                    when (group) {
                        "Network" -> { Nav.networkTool.value = t; Nav.go(Screen.NETWORK) }
                        "Discovery" -> when (t) { "Network discovery" -> Nav.go(Screen.DISCOVERY); "SNMP toolkit" -> Nav.go(Screen.SNMP); "LLDP neighbours" -> Nav.go(Screen.LLDP) }
                        "Local terminals" -> LocalShell.Kind.entries.firstOrNull { it.label == t }?.let { Ui.openLocal(it) }
                        else -> when (t) {
                            "SSH tunnels" -> Nav.go(Screen.TUNNELS); "SFTP browser" -> Nav.go(Screen.FILES); "Reports" -> Nav.go(Screen.REPORTS)
                            "Passwords" -> Nav.go(Screen.VAULT); "Activity log" -> Nav.go(Screen.ACTIVITY); else -> Nav.go(Screen.BACKUP)
                        }
                    }
                }) {
                    Spacer(Modifier.width(8.dp))
                    Icon(when (group) { "Network" -> Icons.Default.NetworkCheck; "Local terminals" -> Icons.Default.Terminal; "Remote" -> Icons.Default.SwapHoriz; else -> Icons.Default.Description },
                        null, Modifier.size(15.dp), tint = C.muted)
                    Spacer(Modifier.width(8.dp))
                    Text(t, fontSize = 13.sp)
                }
            }
        }
    }
}

private data class TabInfo(val title: String, val icon: ImageVector, val tint: Color, val dot: Color?)

@Composable
private fun TabStrip(open: List<String>, active: String) {
    val ssh by Graph.ssh.sessions.collectAsState()
    val vnc by Graph.vnc.sessions.collectAsState()
    val locals by LocalShells.list.collectAsState()
    Row(Modifier.fillMaxWidth().background(C.bg).horizontalScroll(rememberScrollState()).padding(start = 4.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        open.forEachIndexed { idx, key ->
            val info: TabInfo = when {
                key == Tabs.HOME -> TabInfo("Home", Icons.Default.Home, C.primary, null)
                key.startsWith("ssh:") -> ssh.firstOrNull { "ssh:${it.id}" == key }?.let { s ->
                    val st by s.state.collectAsState(); val title by s.title.collectAsState()
                    TabInfo("${idx}. ${title.take(28)}", typeIcon(s.connection.type), typeColor(s.connection.type), sshStateColor(st))
                } ?: TabInfo("…", Icons.Default.Terminal, C.muted, null)
                key.startsWith("vnc:") -> vnc.firstOrNull { "vnc:${it.id}" == key }?.let { s ->
                    val st by s.state.collectAsState()
                    TabInfo("${idx}. ${s.connection.name.take(28)}", Icons.Default.ScreenShare, typeColor(ConnType.VNC), when (st) { is VncState.Connected -> C.ok; is VncState.Connecting -> C.warn; else -> C.bad })
                } ?: TabInfo("…", Icons.Default.ScreenShare, C.muted, null)
                key.startsWith("local:") -> locals.firstOrNull { "local:${it.id}" == key }?.let { s ->
                    TabInfo("${idx}. ${s.kind.label}", Icons.Default.Terminal, Color(0xFF334155), null)
                } ?: TabInfo("…", Icons.Default.Terminal, C.muted, null)
                else -> runCatching { Screen.valueOf(key.removePrefix("tool:")) }.getOrNull()?.let { TabInfo(it.label, it.icon, C.primary, null) } ?: TabInfo(key, Icons.Default.Build, C.muted, null)
            }
            val selected = key == active
            ContextMenuArea(items = {
                buildList {
                    if (key != Tabs.HOME) add(ContextMenuItem("Close tab") { closeTab(key) })
                    add(ContextMenuItem("Close other tabs") { open.filter { it != key && it != Tabs.HOME }.forEach { closeTab(it) } })
                    if (key.startsWith("ssh:")) ssh.firstOrNull { "ssh:${it.id}" == key }?.let { s ->
                        add(ContextMenuItem("Reconnect") { Graph.ssh.reconnect(s) })
                        add(ContextMenuItem("Duplicate session") { val n = Graph.ssh.open(s.connection); Tabs.show("ssh:${n.id}") })
                        add(ContextMenuItem("Edit session…") { Nav.editSession.value = s.connection })
                    }
                }
            }) {
                val src = remember { MutableInteractionSource() }
                val hovered by src.collectIsHoveredAsState()
                Row(Modifier.clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                    .background(if (selected) C.panel else if (hovered) C.hover else C.tab)
                    .hoverable(src).clickable { Tabs.active.value = key }
                    .padding(start = 10.dp, end = if (key == Tabs.HOME) 10.dp else 2.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(info.icon, null, Modifier.size(15.dp), tint = info.tint)
                    Spacer(Modifier.width(6.dp))
                    Text(info.title, fontSize = 12.sp, maxLines = 1, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    info.dot?.let { Spacer(Modifier.width(6.dp)); Dot(it, 7) }
                    if (key != Tabs.HOME) {
                        Spacer(Modifier.width(4.dp))
                        Box(Modifier.size(18.dp).clip(RoundedCornerShape(3.dp)).clickable { closeTab(key) }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Close, "Close", Modifier.size(12.dp), tint = C.muted)
                        }
                    }
                }
            }
        }
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(4.dp)).clickable { Ui.openLocal() }, contentAlignment = Alignment.Center) {
            Tip("New local terminal") { Icon(Icons.Default.Add, "New local terminal", Modifier.size(16.dp), tint = C.muted) }
        }
    }
}

fun closeTab(key: String) {
    when {
        key.startsWith("ssh:") -> Graph.ssh.sessions.value.firstOrNull { "ssh:${it.id}" == key }?.let { Graph.ssh.close(it) }
        key.startsWith("vnc:") -> Graph.vnc.sessions.value.firstOrNull { "vnc:${it.id}" == key }?.let { Graph.vnc.close(it) }
        key.startsWith("local:") -> LocalShells.list.value.firstOrNull { "local:${it.id}" == key }?.let { LocalShells.close(it) }
    }
    Tabs.close(key)
}

@Composable
private fun ToolTab(s: Screen?) {
    when (s) {
        Screen.NETWORK -> NetworkScreen()
        Screen.DISCOVERY -> DiscoveryScreen()
        Screen.SNMP -> SnmpScreen()
        Screen.LLDP -> LldpScreen()
        Screen.TUNNELS -> TunnelsScreen()
        Screen.FILES -> FilesScreen()
        Screen.REPORTS -> ReportsScreen()
        Screen.VAULT -> VaultScreen()
        Screen.ACTIVITY -> ActivityScreen()
        Screen.BACKUP -> BackupScreen()
        Screen.SETTINGS -> SettingsScreen()
        null -> Empty("Unknown tool")
    }
}

@Composable
private fun HomeTab() {
    val scope = rememberCoroutineScope()
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    var q by remember { mutableStateOf("") }
    val recent = conns.filter { it.lastConnectedAt != null }.sortedByDescending { it.lastConnectedAt }.take(10)
    val hits = if (q.isBlank()) emptyList() else conns.filter { c -> listOf(c.name, c.host, c.username, c.tags).any { it.contains(q, true) } }.take(10)
    Box(Modifier.fillMaxSize().background(C.panel), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(top = 40.dp, start = 20.dp, end = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource("icon.png"), null, Modifier.size(64.dp))
            Spacer(Modifier.height(8.dp))
            Text("SysAdmin Pro", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Text("Terminal, remote desktop, file transfer and network tools for Windows", color = C.muted, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigAction(Icons.Default.Terminal, "Start local terminal", "PowerShell on this PC") { Ui.openLocal() }
                BigAction(Icons.Default.AddBox, "New session", "SSH, Telnet, Mosh, RDP or VNC") { scope.launch { Nav.editSession.value = newSession(ensureDefaultFolder()) } }
            }
            Spacer(Modifier.height(20.dp))
            WinTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = "Find existing session or server name…",
                leading = { Icon(Icons.Default.Search, null, Modifier.size(16.dp), tint = C.muted) })
            Spacer(Modifier.height(16.dp))
            val list = if (q.isBlank()) recent else hits
            Text(if (q.isBlank()) "Recent sessions" else "Matching sessions", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            if (list.isEmpty()) Text(if (q.isBlank()) "Sessions you open will appear here." else "No session matches \"$q\".", color = C.muted, fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
            Column(Modifier.fillMaxWidth()) {
                list.forEach { c ->
                    ListRow(false, onClick = { scope.launch { Launcher.open(c) } }) {
                        Icon(typeIcon(c.type), null, Modifier.size(18.dp), tint = typeColor(c.type))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, fontSize = 13.sp)
                            Text("${ConnType.label(c.type)} · ${if (c.username.isNotBlank()) c.username + "@" else ""}${c.host}:${c.port}", fontSize = 11.sp, color = C.muted)
                        }
                        Text(c.lastConnectedAt?.let { Fmt.ago(it) } ?: "", fontSize = 11.sp, color = C.muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun BigAction(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    Row(Modifier.width(250.dp).clip(RoundedCornerShape(6.dp)).background(if (hovered) C.hover else C.bg)
        .hoverable(src).clickable(src, indication = null, onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(32.dp), tint = C.primary)
        Spacer(Modifier.width(12.dp))
        Column { Text(title, fontWeight = FontWeight.SemiBold); Text(sub, fontSize = 12.sp, color = C.muted) }
    }
}

@Composable
private fun StatusBar() {
    val ssh by Graph.ssh.sessions.collectAsState()
    val vnc by Graph.vnc.sessions.collectAsState()
    val locals by LocalShells.list.collectAsState()
    val tunnels by Graph.tunnels.groups.collectAsState()
    val transfers by Graph.transfers.items.collectAsState()
    val online by Graph.network.online.collectAsState()
    val connected = ssh.count { it.state.collectAsState().value == SshState.Connected } + vnc.count { it.state.collectAsState().value is VncState.Connected }
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
        Row(Modifier.fillMaxWidth().background(C.toolbar).padding(horizontal = 10.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) { Dot(if (online) C.ok else C.bad, 7); Spacer(Modifier.width(5.dp)); Text(if (online) "Network: ${Graph.network.describe()}" else "Offline", fontSize = 11.sp, color = C.muted) }
            Text("$connected remote session(s) · ${locals.size} local", fontSize = 11.sp, color = C.muted)
            Text("${tunnels.size} server(s) with tunnels", fontSize = 11.sp, color = C.muted)
            Text("${transfers.count { it.state.value.active }} transfer(s) running", fontSize = 11.sp, color = C.muted)
            Spacer(Modifier.weight(1f))
            Text("SysAdmin Pro ${BuildConfig.VERSION_NAME}", fontSize = 11.sp, color = C.muted)
        }
    }
}

@Composable
private fun AboutDialog(onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, windowTitle = "About SysAdmin Pro", title = { Text("SysAdmin Pro for Windows") }, text = {
        Column(Modifier.width(440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            KV(listOf("Version" to BuildConfig.VERSION_NAME, "Java" to System.getProperty("java.version"),
                "Windows" to "${System.getProperty("os.name")} ${System.getProperty("os.version")}", "Data folder" to AppPaths.home.absolutePath), 110)
            Spacer(Modifier.height(6.dp))
            Text("Shortcuts", fontWeight = FontWeight.SemiBold)
            KV(listOf("Ctrl+Shift+T" to "New local terminal", "Ctrl+Shift+N" to "New session", "Ctrl+Tab" to "Next tab", "Ctrl+Shift+W" to "Close tab",
                "Ctrl+Shift+C / V" to "Copy / paste in terminal", "Shift+PgUp/PgDn" to "Scroll back", "Ctrl + wheel" to "Terminal font size"), 140)
        }
    }, confirmButton = { Button(onClick = onClose) { Text("OK") } },
        dismissButton = { OutlinedButton(onClick = { Graph.files.reveal(AppPaths.home) }) { Text("Open data folder") } })
}
