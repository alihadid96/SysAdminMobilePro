package com.sysadminpro.mobile.feature.vnc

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.ImmersiveMode
import com.sysadminpro.mobile.ui.components.KeepScreenOn
import com.sysadminpro.mobile.ui.components.PasswordPrompt
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class VncViewModel @Inject constructor(val vnc: VncManager, val settings: AppSettings) : ViewModel()

@Composable
fun VncScreen(sessionId: String, vm: VncViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val sessions by vm.vnc.sessions.collectAsStateWithLifecycle()
    val s = sessions.firstOrNull { it.id == sessionId }
    if (s == null) {
        Column { AppTopBar("VNC", onBack = { nav.popBackStack() }); EmptyState(Icons.Filled.Keyboard, "Session closed", "Open a VNC profile from a folder to connect.") }
        return
    }
    val state by s.state.collectAsStateWithLifecycle()
    val quality by s.quality.collectAsStateWithLifecycle()
    val size by s.size.collectAsStateWithLifecycle()
    val note by s.note.collectAsStateWithLifecycle()
    val settings by vm.settings.state.collectAsStateWithLifecycle()
    val extras = remember(s.connection) { ConnExtras.of(s.connection) }
    var view by remember { mutableStateOf<VncView?>(null) }
    var full by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var keysOpen by remember { mutableStateOf(true) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var sup by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf(false) }
    var scaleMode by remember { mutableStateOf(extras.vncScale) }
    var resDialog by remember { mutableStateOf(false) }
    var askPw by remember { mutableStateOf(false) }

    KeepScreenOn(settings.keepScreenOn && state is VncState.Connected)
    ImmersiveMode(full)
    DisposableEffect(s.id) { onDispose { s.onFrame = {} } }

    Column(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
        if (!full) AppTopBar(s.connection.name, "${size.first}×${size.second} · ${quality.label}${if (quality.latencyMs > 0) " · ${quality.latencyMs} ms" else ""}",
            onBack = { nav.popBackStack() }) {
            Icon(Icons.Filled.SignalCellularAlt, "Quality", tint = when (quality.label) {
                "Excellent", "Good" -> Color(0xFF22C55E); "Fair" -> Color(0xFFEAB308); "Poor" -> Color(0xFFEF4444); else -> MaterialTheme.colorScheme.onSurfaceVariant
            }, modifier = Modifier.padding(end = 4.dp))
            IconButton(onClick = { view?.showKeyboard() }) { Icon(Icons.Filled.Keyboard, "Keyboard") }
            IconButton(onClick = { full = true }) { Icon(Icons.Filled.Fullscreen, "Full screen") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    listOf("fit" to "Scale: fit screen", "fill" to "Scale: fill screen", "1:1" to "Scale: 1:1 pixels").forEach { (k, l) ->
                        DropdownMenuItem(text = { Text((if (scaleMode == k) "✓ " else "") + l) }, onClick = { menu = false; scaleMode = k; view?.scaleMode = k })
                    }
                    DropdownMenuItem(text = { Text((if (drag) "✓ " else "") + "Drag holds left button") }, onClick = { menu = false; drag = !drag; view?.dragMode = drag })
                    DropdownMenuItem(text = { Text("Remote resolution…") }, onClick = { menu = false; resDialog = true })
                    DropdownMenuItem(text = { Text("Send clipboard to server") }, leadingIcon = { Icon(Icons.Filled.ContentPaste, null) }, onClick = {
                        menu = false
                        val t = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                        if (!t.isNullOrEmpty()) { s.client?.clipboard(t); Toast.makeText(ctx, "Clipboard sent", Toast.LENGTH_SHORT).show() }
                    })
                    DropdownMenuItem(text = { Text("Ctrl+Alt+Del") }, onClick = { menu = false; view?.sendCtrlAltDel() })
                    DropdownMenuItem(text = { Text("Refresh screen") }, onClick = { menu = false; s.client?.requestUpdate(false) })
                    DropdownMenuItem(text = { Text("Reconnect") }, leadingIcon = { Icon(Icons.Filled.Refresh, null) }, onClick = { menu = false; vm.vnc.reconnect(s) })
                    DropdownMenuItem(text = { Text("Disconnect", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; vm.vnc.close(s); nav.popBackStack() })
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { c -> VncView(c).apply { this.scaleMode = scaleMode; viewOnly = extras.vncViewOnly } },
                update = { v ->
                    if (v.session !== s) v.session = s
                    s.onFrame = { v.postInvalidate() }
                    v.onStickyConsumed = { ctrl = false; alt = false; sup = false }
                    view = v
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (full) SmallFloatingActionButton(onClick = { full = false }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f)) { Icon(Icons.Filled.FullscreenExit, "Exit full screen") }
            when (val st = state) {
                is VncState.Connecting -> Overlay { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text(note ?: "Connecting to ${s.connection.host}:${s.connection.port}…") } }
                is VncState.Failed -> Overlay {
                    Column {
                        Text("Connection failed", style = MaterialTheme.typography.titleMedium)
                        Text(st.message, style = MaterialTheme.typography.bodySmall)
                        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { if (st.needsPassword) askPw = true else vm.vnc.reconnect(s) }) { Text(if (st.needsPassword) "Enter password" else "Retry") }
                            TextButton(onClick = { vm.vnc.close(s); nav.popBackStack() }) { Text("Close") }
                        }
                    }
                }
                is VncState.Disconnected -> Overlay {
                    Column {
                        Text("Disconnected", style = MaterialTheme.typography.titleMedium)
                        Text(st.reason, style = MaterialTheme.typography.bodySmall)
                        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.vnc.reconnect(s) }) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Reconnect") }
                            TextButton(onClick = { vm.vnc.close(s); nav.popBackStack() }) { Text("Close") }
                        }
                    }
                }
                else -> {}
            }
        }
        if (state is VncState.Connected && !extras.vncViewOnly) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).horizontalScroll(rememberScrollState()).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Key(if (keysOpen) "▾" else "▸", false) { keysOpen = !keysOpen }
                Key("⌨", false) { view?.showKeyboard() }
                Key("ESC", false) { view?.typeKeysym(0xFF1B) }
                Key("TAB", false) { view?.typeKeysym(0xFF09) }
                Key("CTRL", ctrl) { ctrl = !ctrl; view?.ctrlSticky = ctrl }
                Key("ALT", alt) { alt = !alt; view?.altSticky = alt }
                Key("WIN", sup) { sup = !sup; view?.superSticky = sup }
                if (keysOpen) {
                    Key("↑", false) { view?.typeKeysym(0xFF52) }
                    Key("↓", false) { view?.typeKeysym(0xFF54) }
                    Key("←", false) { view?.typeKeysym(0xFF51) }
                    Key("→", false) { view?.typeKeysym(0xFF53) }
                    Key("DEL", false) { view?.typeKeysym(0xFFFF) }
                    Key("HOME", false) { view?.typeKeysym(0xFF50) }
                    Key("END", false) { view?.typeKeysym(0xFF57) }
                    Key("PGUP", false) { view?.typeKeysym(0xFF55) }
                    Key("PGDN", false) { view?.typeKeysym(0xFF56) }
                    (1..12).forEach { n -> Key("F$n", false) { view?.typeKeysym(0xFFBE + n - 1) } }
                    Key("Ctrl+Alt+Del", false) { view?.sendCtrlAltDel() }
                }
            }
        }
    }

    if (askPw) PasswordPrompt("VNC password for ${s.connection.name}", "${s.connection.host}:${s.connection.port}\nUsed for this session only.",
        onSubmit = { pw -> askPw = false; vm.vnc.reconnect(s, pw) }, onDismiss = { askPw = false })
    if (resDialog) {
        var w by remember { mutableStateOf(size.first.toString()) }
        var h by remember { mutableStateOf(size.second.toString()) }
        AlertDialog(onDismissRequest = { resDialog = false }, title = { Text("Remote resolution") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.client?.supportsResize != true) Text("This server did not announce resolution changes (ExtendedDesktopSize). The request may be ignored; use local scaling and pinch-zoom instead.",
                        style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1280 to 720, 1366 to 768, 1920 to 1080).forEach { (a, b) -> TextButton(onClick = { w = "$a"; h = "$b" }) { Text("${a}×$b", fontFamily = FontFamily.Monospace) } }
                    }
                    Row { Field(w, { w = it.filter(Char::isDigit) }, "Width", Modifier.weight(1f)); Spacer(Modifier.width(8.dp)); Field(h, { h = it.filter(Char::isDigit) }, "Height", Modifier.weight(1f)) }
                }
            },
            confirmButton = { TextButton(onClick = {
                val ww = w.toIntOrNull(); val hh = h.toIntOrNull()
                if (ww != null && hh != null && ww in 320..8192 && hh in 200..8192) s.client?.setDesktopSize(ww, hh)
                resDialog = false
            }) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { resDialog = false }) { Text("Cancel") } })
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.Overlay(content: @Composable () -> Unit) {
    Surface(Modifier.align(Alignment.Center).padding(24.dp), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun Key(label: String, active: Boolean, action: () -> Unit) {
    Surface(onClick = action, shape = RoundedCornerShape(8.dp), color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest) {
        Text(label, Modifier.padding(horizontal = 11.dp, vertical = 8.dp), fontFamily = FontFamily.Monospace,
            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge)
    }
}
