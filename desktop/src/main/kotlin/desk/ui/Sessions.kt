package desk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.feature.ssh.SshSession
import com.sysadminpro.mobile.feature.ssh.SshState
import desk.Graph
import desk.term.TerminalPane
import desk.vnc.VncPane
import desk.vnc.VncSession
import desk.vnc.VncState
import desk.vnc.sendCtrlAltDel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Per-session screen update counters (the emulator calls back from network threads). */
private val updateFlows = HashMap<String, MutableStateFlow<Long>>()
private fun updatesFor(s: SshSession): MutableStateFlow<Long> = synchronized(updateFlows) {
    updateFlows.getOrPut(s.id) { MutableStateFlow(0L).also { f -> s.onScreenUpdate = { f.value = f.value + 1 } } }
}

@Composable
fun SessionsScreen() {
    val ssh by Graph.ssh.sessions.collectAsState()
    val vnc by Graph.vnc.sessions.collectAsState()
    val active by Nav.activeSession.collectAsState()
    val ids = ssh.map { it.id } + vnc.map { it.id }
    val current = active?.takeIf { it in ids } ?: ids.firstOrNull()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            ssh.forEach { s ->
                val st by s.state.collectAsState()
                val title by s.title.collectAsState()
                SessionTab(title, ConnType.label(s.protocol), stateColor(st), s.id == current, onClick = { Nav.activeSession.value = s.id }) { Graph.ssh.close(s) }
            }
            vnc.forEach { s ->
                val st by s.state.collectAsState()
                SessionTab(s.connection.name, "VNC", when (st) { is VncState.Connected -> C.ok; is VncState.Connecting -> C.warn; else -> C.bad },
                    s.id == current, onClick = { Nav.activeSession.value = s.id }) { Graph.vnc.close(s) }
            }
            if (ids.isEmpty()) Text("No open sessions", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
        }
        val s = ssh.firstOrNull { it.id == current }
        val v = vnc.firstOrNull { it.id == current }
        when {
            s != null -> key(s.id) { ShellSession(s) }
            v != null -> key(v.id) { VncSessionView(v) }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Open a connection to start a terminal or remote desktop session.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { Nav.go(Screen.CONNECTIONS) }) { Text("Go to connections") }
                }
            }
        }
    }
}

private fun stateColor(st: SshState) = when (st) { SshState.Connected -> C.ok; SshState.Connecting -> C.warn; else -> C.bad }

@Composable
private fun SessionTab(title: String, kind: String, color: Color, selected: Boolean, onClick: () -> Unit, onClose: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.small, color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        modifier = Modifier.clickable(onClick = onClick)) {
        Row(Modifier.padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Dot(color, 8); Spacer(Modifier.width(8.dp))
            Text(title.take(32), fontSize = 13.sp, maxLines = 1)
            Spacer(Modifier.width(6.dp))
            Text(kind, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, "Close", Modifier.size(14.dp)) }
        }
    }
}

@Composable
private fun ShellSession(s: SshSession) {
    val scope = rememberCoroutineScope()
    val st by s.state.collectAsState()
    val note by s.note.collectAsState()
    val updates = remember(s) { updatesFor(s) }
    var font by remember(s) { mutableStateOf(s.connection.termFontSize.takeIf { it in 8..32 } ?: Graph.settings.value.termFontSize) }
    var theme by remember(s) { mutableStateOf(s.connection.termTheme.ifBlank { Graph.settings.value.termTheme }) }
    var pw by remember(s) { mutableStateOf("") }
    val focus = remember(s) { FocusRequester() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${s.connection.username.ifBlank { "" }}${if (s.connection.username.isNotBlank()) "@" else ""}${s.connection.host}:${s.connection.port}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
            Text(when (val x = st) { SshState.Connected -> "Connected"; SshState.Connecting -> "Connecting…"; is SshState.Disconnected -> x.reason; is SshState.Failed -> if (x.message == "PASSWORD_REQUIRED") "Password required" else x.message },
                fontSize = 13.sp, color = stateColor(st), maxLines = 1, modifier = Modifier.weight(1f))
            note?.let { Text(it, fontSize = 12.sp, color = C.warn, maxLines = 1) }
            IconButton(onClick = { val t = s.emulator.screenText(); copyText(t); Toasts.show("Screen copied") }) { Icon(Icons.Default.ContentCopy, "Copy screen") }
            IconButton(onClick = { clipboardText()?.let { t -> val clean = t.replace("\r\n", "\r").replace('\n', '\r'); s.write((if (s.emulator.bracketedPaste) "\u001b[200~$clean\u001b[201~" else clean).toByteArray()) }; focus.requestFocus() }) { Icon(Icons.Default.ContentPaste, "Paste") }
            IconButton(onClick = { font = (font - 1).coerceAtLeast(8) }) { Icon(Icons.Default.ZoomOut, "Smaller font") }
            IconButton(onClick = { font = (font + 1).coerceAtMost(32) }) { Icon(Icons.Default.ZoomIn, "Larger font") }
            Picker("Theme", com.sysadminpro.mobile.feature.terminal.TermThemes.all.map { it.name }, theme, { it }, { theme = it; focus.requestFocus() }, Modifier.width(170.dp))
            if (st !is SshState.Connected && st !is SshState.Connecting) Button(onClick = { Graph.ssh.reconnect(s) }) { Text("Reconnect", maxLines = 1) }
            else OutlinedButton(onClick = { Graph.ssh.disconnect(s, "Disconnected by user") }) { Text("Disconnect", maxLines = 1, softWrap = false) }
        }
        val failed = st as? SshState.Failed
        if (failed?.message == "PASSWORD_REQUIRED") {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(pw, { pw = it }, "Password for ${s.connection.username}@${s.connection.host}", Modifier.width(380.dp), password = true)
                Button(enabled = pw.isNotEmpty(), onClick = { val p = pw; pw = ""; Graph.ssh.reconnect(s, p) }) { Text("Sign in") }
                Text("Not saved — add it to the profile to store it in the vault.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TerminalPane(s.emulator, s, updates, font, theme, Modifier.fillMaxSize().padding(4.dp), onFontSize = { font = it },
            onCommand = { cmd -> Graph.ssh.recordCommand(s.connection.id, cmd) }, focus = focus)
    }
}

@Composable
private fun VncSessionView(s: VncSession) {
    val st by s.state.collectAsState()
    val q by s.quality.collectAsState()
    val size by s.size.collectAsState()
    val note by s.note.collectAsState()
    val ex = remember(s) { ConnExtras.of(s.connection) }
    var scale by remember(s) { mutableStateOf(ex.vncScale) }
    var viewOnly by remember(s) { mutableStateOf(ex.vncViewOnly) }
    var pw by remember(s) { mutableStateOf("") }
    val focus = remember(s) { FocusRequester() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${s.connection.host}:${s.connection.port}  ·  ${size.first}×${size.second}  ·  ${q.label}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(when (val x = st) { is VncState.Connected -> "Connected"; is VncState.Connecting -> "Connecting…"; is VncState.Disconnected -> x.reason; is VncState.Failed -> x.message },
                fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f), color = if (st is VncState.Connected) C.ok else C.warn)
            note?.let { Text(it, fontSize = 12.sp, color = C.warn, maxLines = 1) }
            Choice(listOf("fit", "fill", "1:1"), scale, { scale = it; focus.requestFocus() })
            FilterChip(viewOnly, { viewOnly = !viewOnly }, label = { Text("View only") })
            TextButton(onClick = { sendCtrlAltDel(s) }) { Text("Ctrl+Alt+Del") }
            TextButton(onClick = { clipboardText()?.let { t -> s.client?.clipboard(t) }; Toasts.show("Clipboard sent to remote") }) { Text("Send clipboard") }
            if (st is VncState.Disconnected || st is VncState.Failed) Button(onClick = { Graph.vnc.reconnect(s) }) { Text("Reconnect") }
        }
        val f = st as? VncState.Failed
        if (f?.needsPassword == true) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(pw, { pw = it }, "VNC password", Modifier.width(320.dp), password = true)
                Button(enabled = pw.isNotEmpty(), onClick = { val p = pw; pw = ""; Graph.vnc.reconnect(s, p) }) { Text("Connect") }
            }
        }
        VncPane(s, scale, viewOnly, Modifier.fillMaxSize(), focus)
    }
}
