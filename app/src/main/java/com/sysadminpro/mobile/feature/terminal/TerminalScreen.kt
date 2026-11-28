package com.sysadminpro.mobile.feature.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.feature.ssh.SshSession
import com.sysadminpro.mobile.feature.ssh.SshState
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.PasswordPrompt
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TerminalViewModel @Inject constructor(val ssh: SshManager, private val db: AppDatabase) : ViewModel() {
    val sessions = ssh.sessions
    fun saveConfig(s: SshSession, fontSize: Int? = null, theme: String? = null) = viewModelScope.launch {
        val c = db.connections().get(s.connection.id) ?: return@launch
        db.connections().update(c.copy(termFontSize = fontSize ?: c.termFontSize, termTheme = theme ?: c.termTheme))
    }
    suspend fun history(s: SshSession) = ssh.history(s.connection.id)
}

@Composable
fun TerminalScreen(initialId: String?, vm: TerminalViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf(initialId) }
    var splitId by remember { mutableStateOf<String?>(null) }
    val wide = LocalConfiguration.current.screenWidthDp >= 720
    val current = sessions.firstOrNull { it.id == selected } ?: sessions.lastOrNull()
    LaunchedEffect(sessions.size) { if (sessions.none { it.id == selected }) selected = sessions.lastOrNull()?.id }

    Column(Modifier.fillMaxSize().imePadding()) {
        AppTopBar("Terminal", current?.let { "${it.connection.username}@${it.connection.host}" } ?: "No sessions", onBack = { nav.popBackStack() }) {
            if (wide && sessions.size > 1) IconButton(onClick = { splitId = if (splitId == null) sessions.firstOrNull { it.id != current?.id }?.id else null }) {
                Icon(Icons.Filled.VerticalSplit, "Split screen")
            }
        }
        if (sessions.isEmpty()) {
            EmptyState(Icons.Filled.Terminal, "No active SSH sessions", "Open a folder and tap an SSH server to connect.")
            return@Column
        }
        ScrollableTabRow(selectedTabIndex = sessions.indexOf(current).coerceAtLeast(0), edgePadding = 8.dp, containerColor = MaterialTheme.colorScheme.background) {
            sessions.forEach { s ->
                val st by s.state.collectAsStateWithLifecycle()
                val title by s.title.collectAsStateWithLifecycle()
                Tab(selected = s.id == current?.id, onClick = { selected = s.id }, text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(8.dp).height(8.dp).background(when (st) { is SshState.Connected -> Color(0xFF22C55E); is SshState.Connecting -> Color(0xFFEAB308); else -> Color(0xFFEF4444) }, RoundedCornerShape(4.dp)))
                        Spacer(Modifier.width(6.dp)); Text(title.take(22), maxLines = 1)
                    }
                })
            }
        }
        val split = splitId?.let { id -> sessions.firstOrNull { it.id == id && it.id != current?.id } }
        Row(Modifier.weight(1f)) {
            if (current != null) TerminalPane(current, vm, Modifier.weight(1f), onClose = { vm.ssh.close(current) })
            if (wide && split != null) {
                Spacer(Modifier.width(2.dp).fillMaxSize().background(MaterialTheme.colorScheme.outline))
                TerminalPane(split, vm, Modifier.weight(1f), onClose = { vm.ssh.close(split); splitId = null })
            }
        }
    }
}

@Composable
private fun TerminalPane(s: SshSession, vm: TerminalViewModel, modifier: Modifier, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by s.state.collectAsStateWithLifecycle()
    var view by remember { mutableStateOf<TerminalView?>(null) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<List<String>?>(null) }
    var askPassword by remember { mutableStateOf(false) }
    val palette = TermThemes.byName(s.connection.termTheme)

    LaunchedEffect(state) { if (state is SshState.Failed && (state as SshState.Failed).message == "PASSWORD_REQUIRED") askPassword = true }
    DisposableEffect(s.id) { onDispose { s.onScreenUpdate = {} } }

    Column(modifier.background(Color(palette.bg))) {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.connection.name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f).padding(start = 8.dp), maxLines = 1)
            IconButton(onClick = { view?.showKeyboard() }) { Icon(Icons.Filled.Keyboard, "Keyboard") }
            IconButton(onClick = {
                val text = s.emulator.screenText()
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("terminal", text))
                Toast.makeText(ctx, "Screen copied", Toast.LENGTH_SHORT).show()
            }) { Icon(Icons.Filled.ContentCopy, "Copy") }
            IconButton(onClick = {
                val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                val t = clip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                if (!t.isNullOrEmpty()) view?.paste(t)
            }) { Icon(Icons.Filled.ContentPaste, "Paste") }
            IconButton(onClick = { scope.launch { history = vm.history(s) } }) { Icon(Icons.Filled.History, "History") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Reconnect") }, leadingIcon = { Icon(Icons.Filled.Refresh, null) }, onClick = { menu = false; vm.ssh.reconnect(s) })
                    DropdownMenuItem(text = { Text("Copy full scrollback") }, onClick = {
                        menu = false
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("terminal", s.emulator.transcript()))
                    })
                    DropdownMenuItem(text = { Text("Font larger") }, onClick = { view?.let { it.fontSizeSp += 1; vm.saveConfig(s, fontSize = it.fontSizeSp) } })
                    DropdownMenuItem(text = { Text("Font smaller") }, onClick = { view?.let { it.fontSizeSp -= 1; vm.saveConfig(s, fontSize = it.fontSizeSp) } })
                    TermThemes.all.forEach { p ->
                        DropdownMenuItem(text = { Text("Theme: ${p.name}") }, onClick = { menu = false; view?.palette = p; vm.saveConfig(s, theme = p.name) })
                    }
                    DropdownMenuItem(text = { Text("Send Ctrl+C") }, onClick = { menu = false; view?.sendKey("\u0003") })
                    DropdownMenuItem(text = { Text("Close session", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onClose() })
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { c -> TerminalView(c).apply { fontSizeSp = s.connection.termFontSize; this.palette = palette } },
                update = { v ->
                    if (v.emulator !== s.emulator) {
                        v.emulator = s.emulator
                        v.client = s
                        v.palette = TermThemes.byName(s.connection.termTheme)
                        v.fontSizeSp = s.connection.termFontSize
                        v.onInputLine = { line -> vm.ssh.recordCommand(s.connection.id, line) }
                    }
                    v.onStickyConsumed = { ctrl = false; alt = false }
                    v.onFontSizeChanged = { size -> vm.saveConfig(s, fontSize = size) }
                    s.onScreenUpdate = { v.postInvalidate() }
                    view = v
                    if (state is SshState.Connected) v.forceResizeNotify()
                },
                modifier = Modifier.fillMaxSize().padding(2.dp),
            )
            when (val st = state) {
                is SshState.Connecting -> Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp))
                        Text("Connecting to ${s.connection.host}…")
                    }
                }
                is SshState.Failed -> if (st.message != "PASSWORD_REQUIRED") StatusOverlay("Connection failed", st.message, onRetry = { vm.ssh.reconnect(s) }, onClose = onClose)
                is SshState.Disconnected -> StatusOverlay("Disconnected", st.reason, onRetry = { vm.ssh.reconnect(s) }, onClose = onClose, compact = true)
                else -> {}
            }
        }
        ExtraKeys(ctrl, alt,
            onCtrl = { ctrl = !ctrl; view?.ctrlSticky = ctrl },
            onAlt = { alt = !alt; view?.altSticky = alt },
            onKey = { seq -> view?.sendKey(seq) },
            appCursor = { s.emulator.appCursorKeys })
    }

    history?.let { h ->
        AlertDialog(onDismissRequest = { history = null }, title = { Text("Command history") },
            text = {
                if (h.isEmpty()) Text("No commands recorded yet for this server.")
                else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(h) { cmd -> TextButton(onClick = { view?.sendText(cmd); history = null }, modifier = Modifier.fillMaxWidth()) {
                        Text(cmd, fontFamily = FontFamily.Monospace, modifier = Modifier.fillMaxWidth(), maxLines = 2)
                    } }
                }
            },
            confirmButton = { TextButton(onClick = { history = null }) { Text("Close") } })
    }
    if (askPassword) PasswordPrompt("Password for ${s.connection.name}", "${s.connection.username}@${s.connection.host}",
        onSubmit = { pw -> askPassword = false; vm.ssh.reconnect(s, pw) }, onDismiss = { askPassword = false })
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.StatusOverlay(title: String, msg: String, onRetry: () -> Unit, onClose: () -> Unit, compact: Boolean = false) {
    Surface(Modifier.align(if (compact) Alignment.BottomCenter else Alignment.Center).padding(16.dp), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 4.dp) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRetry) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Reconnect") }
                TextButton(onClick = onClose) { Text("Close tab") }
            }
        }
    }
}

@Composable
private fun ExtraKeys(ctrl: Boolean, alt: Boolean, onCtrl: () -> Unit, onAlt: () -> Unit, onKey: (String) -> Unit, appCursor: () -> Boolean) {
    fun arrow(c: Char) = if (appCursor()) "\u001bO$c" else "\u001b[$c"
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).horizontalScroll(rememberScrollState()).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        K("ESC", false) { onKey("\u001b") }
        K("CTRL", ctrl, onCtrl)
        K("ALT", alt, onAlt)
        K("TAB", false) { onKey("\t") }
        K("↑", false) { onKey(arrow('A')) }
        K("↓", false) { onKey(arrow('B')) }
        K("←", false) { onKey(arrow('D')) }
        K("→", false) { onKey(arrow('C')) }
        K("HOME", false) { onKey("\u001b[H") }
        K("END", false) { onKey("\u001b[F") }
        K("PGUP", false) { onKey("\u001b[5~") }
        K("PGDN", false) { onKey("\u001b[6~") }
        K("|", false) { onKey("|") }
        K("/", false) { onKey("/") }
        K("-", false) { onKey("-") }
        K("~", false) { onKey("~") }
        K("F1", false) { onKey("\u001bOP") }
        K("F2", false) { onKey("\u001bOQ") }
        K("F10", false) { onKey("\u001b[21~") }
    }
}

@Composable
private fun K(label: String, active: Boolean, action: () -> Unit) {
    Surface(onClick = action, shape = RoundedCornerShape(8.dp), color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 9.dp), fontFamily = FontFamily.Monospace,
            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge)
    }
}
