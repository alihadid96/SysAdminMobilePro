package desk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.feature.ssh.SshSession
import com.sysadminpro.mobile.feature.ssh.SshState
import com.sysadminpro.mobile.feature.terminal.TermThemes
import desk.Graph
import desk.term.LocalShell
import desk.term.TerminalPane
import desk.vnc.VncPane
import desk.vnc.VncSession
import desk.vnc.VncState
import desk.vnc.sendCtrlAltDel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow

/** Per-session screen update counters, coalesced at ~60Hz so the terminal stays responsive during big output bursts. */
private val updateFlows = HashMap<String, MutableStateFlow<Long>>()
private val updateDirty = HashMap<String, java.util.concurrent.atomic.AtomicBoolean>()
private val tickScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
private val tickJob: Unit = run {
    tickScope.launch {
        while (true) {
            kotlinx.coroutines.delay(16)
            val snapshot = synchronized(updateFlows) { updateDirty.toMap() }
            snapshot.forEach { (id, dirty) ->
                if (dirty.getAndSet(false)) updateFlows[id]?.let { it.value = it.value + 1 }
            }
        }
    }
    Unit
}
fun updatesFor(s: SshSession): MutableStateFlow<Long> = synchronized(updateFlows) {
    updateFlows.getOrPut(s.id) {
        val dirty = java.util.concurrent.atomic.AtomicBoolean(true)
        updateDirty[s.id] = dirty
        s.onScreenUpdate = { dirty.set(true) }
        MutableStateFlow(0L)
    }
}

fun sshStateColor(st: SshState) = when (st) { SshState.Connected -> C.ok; SshState.Connecting -> C.warn; else -> C.bad }

@Composable
private fun SessionBar(content: @Composable RowScope.() -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().background(C.toolbar).padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp), content = content)
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.border))
    }
}

@Composable
private fun TermToolbar(emuText: () -> String, paste: () -> Unit, font: Int, onFont: (Int) -> Unit, theme: String, onTheme: (String) -> Unit) {
    ToolIcon(Icons.Default.ContentCopy, "Copy screen text") { copyText(emuText()); Toasts.show("Screen copied to clipboard") }
    ToolIcon(Icons.Default.ContentPaste, "Paste (Shift+Insert)") { paste() }
    ToolIcon(Icons.Default.ZoomOut, "Smaller font (Ctrl −)") { onFont((font - 1).coerceAtLeast(8)) }
    ToolIcon(Icons.Default.ZoomIn, "Larger font (Ctrl +)") { onFont((font + 1).coerceAtMost(32)) }
    Picker("", TermThemes.all.map { it.name }, theme, { it }, onTheme, Modifier.width(150.dp))
}

@Composable
fun ShellSession(s: SshSession) {
    val st by s.state.collectAsState()
    val note by s.note.collectAsState()
    val updates = remember(s) { updatesFor(s) }
    var font by remember(s) { mutableStateOf(s.connection.termFontSize.takeIf { it in 8..32 } ?: Graph.settings.value.termFontSize) }
    var theme by remember(s) { mutableStateOf(s.connection.termTheme.ifBlank { Graph.settings.value.termTheme }) }
    var pw by remember(s) { mutableStateOf("") }
    val focus = remember(s) { FocusRequester() }
    fun paste() {
        clipboardText()?.let { t -> val clean = t.replace("\r\n", "\r").replace('\n', '\r'); s.write((if (s.emulator.bracketedPaste) "\u001b[200~$clean\u001b[201~" else clean).toByteArray()) }
        focus.requestFocus()
    }
    Column(Modifier.fillMaxSize()) {
        SessionBar {
            Dot(sshStateColor(st))
            Spacer(Modifier.width(6.dp))
            Text(when (val x = st) {
                SshState.Connected -> "${s.connection.username.ifBlank { "" }}${if (s.connection.username.isNotBlank()) "@" else ""}${s.connection.host}:${s.connection.port}"
                SshState.Connecting -> "Connecting to ${s.connection.host}…"
                is SshState.Disconnected -> x.reason
                is SshState.Failed -> if (x.message == "PASSWORD_REQUIRED") "Password required" else x.message
            }, fontSize = 12.sp, color = C.muted, maxLines = 1, modifier = Modifier.weight(1f))
            note?.let { Text(it, fontSize = 12.sp, color = C.warn, maxLines = 1) }
            TermToolbar({ s.emulator.screenText() }, ::paste, font, { font = it }, theme, { theme = it; focus.requestFocus() })
            if (st !is SshState.Connected && st !is SshState.Connecting) ToolIcon(Icons.Default.Refresh, "Reconnect") { Graph.ssh.reconnect(s) }
            else ToolIcon(Icons.Default.LinkOff, "Disconnect") { Graph.ssh.disconnect(s, "Disconnected by user") }
        }
        val failed = st as? SshState.Failed
        if (failed?.message == "PASSWORD_REQUIRED") {
            Row(Modifier.fillMaxWidth().background(C.panel).padding(10.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(pw, { pw = it }, "Password for ${s.connection.username}@${s.connection.host}", Modifier.width(360.dp), password = true)
                Button(enabled = pw.isNotEmpty(), onClick = { val p = pw; pw = ""; Graph.ssh.reconnect(s, p) }) { Text("Connect") }
                Text("Save it in the session settings to skip this prompt.", fontSize = 12.sp, color = C.muted)
            }
        }
        TerminalPane(s.emulator, s, updates, font, theme, Modifier.fillMaxSize(), onFontSize = { font = it },
            onCommand = { cmd -> Graph.ssh.recordCommand(s.connection.id, cmd) }, focus = focus)
    }
}

@Composable
fun LocalShellView(s: LocalShell) {
    val title by s.title.collectAsState()
    val alive by s.alive.collectAsState()
    var font by remember(s) { mutableStateOf(Graph.settings.value.termFontSize) }
    var theme by remember(s) { mutableStateOf(Graph.settings.value.termTheme) }
    val focus = remember(s) { FocusRequester() }
    Column(Modifier.fillMaxSize()) {
        SessionBar {
            Dot(if (alive) C.ok else C.muted)
            Spacer(Modifier.width(6.dp))
            Text("${s.kind.label} — $title", fontSize = 12.sp, color = C.muted, maxLines = 1, modifier = Modifier.weight(1f))
            TermToolbar({ s.emulator.screenText() }, {
                clipboardText()?.let { t -> val clean = t.replace("\r\n", "\r").replace('\n', '\r'); s.write((if (s.emulator.bracketedPaste) "\u001b[200~$clean\u001b[201~" else clean).toByteArray()) }
                focus.requestFocus()
            }, font, { font = it }, theme, { theme = it; focus.requestFocus() })
        }
        TerminalPane(s.emulator, s, s.updates, font, theme, Modifier.fillMaxSize(), onFontSize = { font = it }, focus = focus)
    }
}

@Composable
fun VncSessionView(s: VncSession) {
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
        SessionBar {
            Dot(when (st) { is VncState.Connected -> C.ok; is VncState.Connecting -> C.warn; else -> C.bad })
            Spacer(Modifier.width(6.dp))
            Text(when (val x = st) {
                is VncState.Connected -> "${s.connection.host}:${s.connection.port}  ·  ${size.first}×${size.second}  ·  ${q.label}"
                is VncState.Connecting -> "Connecting…"
                is VncState.Disconnected -> x.reason
                is VncState.Failed -> x.message
            }, fontSize = 12.sp, maxLines = 1, color = C.muted, modifier = Modifier.weight(1f))
            note?.let { Text(it, fontSize = 12.sp, color = C.warn, maxLines = 1) }
            Choice(listOf("fit", "fill", "1:1"), scale, { scale = it; focus.requestFocus() }) { when (it) { "fit" -> "Fit"; "fill" -> "Fill"; else -> "100%" } }
            Spacer(Modifier.width(4.dp))
            FilterChip(viewOnly, { viewOnly = !viewOnly }, label = { Text("View only") })
            ToolIcon(Icons.Default.Keyboard, "Send Ctrl+Alt+Del") { sendCtrlAltDel(s) }
            ToolIcon(Icons.Default.ContentPaste, "Send clipboard to remote") { clipboardText()?.let { t -> s.client?.clipboard(t) }; Toasts.show("Clipboard sent") }
            if (st is VncState.Disconnected || st is VncState.Failed) ToolIcon(Icons.Default.Refresh, "Reconnect") { Graph.vnc.reconnect(s) }
        }
        val f = st as? VncState.Failed
        if (f?.needsPassword == true) {
            Row(Modifier.fillMaxWidth().background(C.panel).padding(10.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(pw, { pw = it }, "VNC password", Modifier.width(300.dp), password = true)
                Button(enabled = pw.isNotEmpty(), onClick = { val p = pw; pw = ""; Graph.vnc.reconnect(s, p) }) { Text("Connect") }
            }
        }
        Box(Modifier.fillMaxSize().background(Color(0xFF101010))) { VncPane(s, scale, viewOnly, Modifier.fillMaxSize(), focus) }
    }
}
