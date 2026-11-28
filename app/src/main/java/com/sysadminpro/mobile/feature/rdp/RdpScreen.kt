package com.sysadminpro.mobile.feature.rdp

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.PasswordPrompt
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RdpViewModel @Inject constructor(val rdp: RdpManager) : ViewModel()

@Composable
fun RdpScreen(sessionId: String, vm: RdpViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessions by vm.rdp.sessions.collectAsStateWithLifecycle()
    var currentId by remember { mutableStateOf(sessionId) }
    val s = sessions.firstOrNull { it.id == currentId }
    var fullscreen by remember { mutableStateOf(false) }
    var askPw by remember { mutableStateOf(false) }

    val activity = ctx as? Activity
    DisposableEffect(fullscreen) {
        val win = activity?.window
        if (win != null) {
            val ctl = WindowCompat.getInsetsController(win, win.decorView)
            if (fullscreen) { ctl.hide(WindowInsetsCompat.Type.systemBars()); ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
            else ctl.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if (win != null) WindowCompat.getInsetsController(win, win.decorView).show(WindowInsetsCompat.Type.systemBars()) }
    }

    if (s == null) {
        Column { EmptyState(Icons.Filled.Mouse, "RDP session closed", "Open an RDP profile from a folder to connect."); TextButton(onClick = { nav.popBackStack() }) { Text("Back") } }
        return
    }
    val state by s.state.collectAsStateWithLifecycle()
    var mode by remember(s.id) { mutableStateOf(s.mode) }

    Column(Modifier.fillMaxSize().background(Color(0xFF05080F)).imePadding()) {
        if (!fullscreen) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.Filled.Close, "Leave (session stays open)") }
            Column(Modifier.weight(1f)) {
                Text(s.connection.name, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(when (val st = state) { is RdpState.Connected -> "Connected"; is RdpState.Connecting, RdpState.Loading -> "Connecting…"; is RdpState.Failed -> st.message; is RdpState.Disconnected -> st.reason },
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (sessions.size > 1) sessions.filter { it.id != s.id }.take(2).forEach { o ->
                TextButton(onClick = { currentId = o.id }) { Text(o.connection.name.take(10)) }
            }
            IconButton(onClick = { fullscreen = !fullscreen }) { Icon(if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen, "Full screen") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { c -> FrameLayout(c).apply { layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) } },
                update = { frame ->
                    val wv = s.webView
                    if (wv != null && wv.parent !== frame) {
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        frame.removeAllViews()
                        frame.addView(wv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    }
                },
                onRelease = { frame -> frame.removeAllViews() },
                modifier = Modifier.fillMaxSize(),
            )
            when (val st = state) {
                is RdpState.Loading, is RdpState.Connecting -> Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp))
                        Text("Connecting via gateway…")
                    }
                }
                is RdpState.Failed, is RdpState.Disconnected -> Surface(Modifier.align(Alignment.Center).padding(16.dp), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(16.dp)) {
                        Text(if (st is RdpState.Failed) "Connection failed" else "Disconnected", style = MaterialTheme.typography.titleMedium)
                        Text(if (st is RdpState.Failed) st.message else (st as RdpState.Disconnected).reason, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                scope.launch {
                                    try { val n = vm.rdp.reconnect(s); currentId = n.id } catch (e: RdpNeedsPasswordException) { askPw = true } catch (_: Exception) {}
                                }
                            }) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Reconnect") }
                            TextButton(onClick = { vm.rdp.close(s); nav.popBackStack() }) { Text("Close") }
                        }
                    }
                }
                else -> {}
            }
        }
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).horizontalScroll(rememberScrollState()).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            AssistChip(onClick = { vm.rdp.showKeyboard(s) }, label = { Text("Keyboard") }, leadingIcon = { Icon(Icons.Filled.Keyboard, null) })
            AssistChip(onClick = { mode = if (mode == "touchpad") "touchscreen" else "touchpad"; vm.rdp.setMode(s, mode) },
                label = { Text(if (mode == "touchpad") "Touchpad" else "Touch") }, leadingIcon = { Icon(if (mode == "touchpad") Icons.Filled.Mouse else Icons.Filled.TouchApp, null) })
            AssistChip(onClick = { vm.rdp.sendKeys(s, listOf(RdpManager.KEY_CTRL, RdpManager.KEY_ALT, RdpManager.KEY_DEL)) }, label = { Text("Ctrl+Alt+Del") })
            AssistChip(onClick = { vm.rdp.sendKeys(s, listOf(RdpManager.KEY_SUPER)) }, label = { Text("Win") })
            AssistChip(onClick = { vm.rdp.sendKeys(s, listOf(RdpManager.KEY_ESC)) }, label = { Text("Esc") })
            AssistChip(onClick = { vm.rdp.sendKeys(s, listOf(RdpManager.KEY_TAB)) }, label = { Text("Tab") })
            AssistChip(onClick = { vm.rdp.sendKeys(s, listOf(RdpManager.KEY_ALT, RdpManager.KEY_TAB)) }, label = { Text("Alt+Tab") })
            AssistChip(onClick = { vm.rdp.sendKeys(s, listOf(RdpManager.KEY_ALT, RdpManager.KEY_F4)) }, label = { Text("Alt+F4") })
            AssistChip(onClick = {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val t = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                if (!t.isNullOrEmpty()) vm.rdp.pasteToRemote(s, t)
            }, label = { Text("Send clipboard") }, leadingIcon = { Icon(Icons.Filled.ContentPaste, null) })
            AssistChip(onClick = { fullscreen = !fullscreen }, label = { Text(if (fullscreen) "Exit full screen" else "Full screen") })
            AssistChip(onClick = { vm.rdp.close(s); nav.popBackStack() }, label = { Text("Disconnect") })
        }
    }
    if (askPw) PasswordPrompt("Password for ${s.connection.name}", s.connection.username, onSubmit = { pw ->
        askPw = false
        scope.launch { try { val n = vm.rdp.reconnect(s, pw); currentId = n.id } catch (_: Exception) {} }
    }, onDismiss = { askPw = false })
}
