package desk.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.TunnelRule
import com.sysadminpro.mobile.feature.tunnels.TunnelState
import com.sysadminpro.mobile.feature.tunnels.TunnelStatus
import desk.Graph
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@Composable
fun TunnelsScreen() {
    val scope = rememberCoroutineScope()
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    val ssh = conns.filter { it.type == ConnType.SSH }
    val wanted by Nav.tunnelConnection.collectAsState()
    var selId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(wanted) { wanted?.let { selId = it; Nav.tunnelConnection.value = null } }
    val sel = ssh.firstOrNull { it.id == selId } ?: ssh.firstOrNull()
    val groups by Graph.tunnels.groups.collectAsState()
    var editing by remember { mutableStateOf<TunnelRule?>(null) }
    val lastError = remember { MutableStateFlow<String?>(null) }
    val err by lastError.collectAsState()

    fun start(c: ConnectionEntity, rules: List<TunnelRule>, pw: String? = null) {
        scope.launch {
            if (!Graph.vault.ensureUnlockedFor(c.credentialId)) { Toasts.show("Vault is locked"); return@launch }
            lastError.value = null
            Graph.tunnels.start(c, rules, pw) { msg ->
                if (msg == "PASSWORD_REQUIRED") scope.launch {
                    val p = PasswordBroker.ask("Sign in to ${c.name}", "Password for ${c.username}@${c.host} (used for the tunnels)") ?: return@launch
                    start(c, rules, p)
                } else lastError.value = msg
            }
        }
    }

    Page("SSH tunnels", "Local (-L), remote (-R) and dynamic SOCKS5 (-D) port forwarding through your SSH servers") {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxSize()) {
            Panel(Modifier.width(280.dp).fillMaxHeight(), title = "SSH servers") {
                if (ssh.isEmpty()) Text("Add an SSH connection first.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(ssh, key = { it.id }) { c ->
                        val active = groups[c.id]?.states?.collectAsState()?.value?.values?.count { it.status == TunnelStatus.ACTIVE } ?: 0
                        val n = ConnExtras.of(c).tunnels.size
                        Surface(onClick = { selId = c.id }, shape = MaterialTheme.shapes.small,
                            color = if (c.id == sel?.id) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(c.name, fontWeight = FontWeight.Medium)
                                    Text("$n rule(s)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (active > 0) Badge("$active active", C.ok)
                            }
                        }
                    }
                }
            }
            if (sel != null) {
                val rules = ConnExtras.of(sel).tunnels
                val states by (groups[sel.id]?.states ?: remember { MutableStateFlow(emptyMap<String, TunnelState>()) }).collectAsState()
                Panel(Modifier.weight(1f).fillMaxHeight(), title = "Rules for ${sel.name}", trailing = {
                    OutlinedButton(enabled = rules.isNotEmpty(), onClick = { start(sel, rules) }) { Text("Start all") }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { Graph.tunnels.stopAll(sel.id) }) { Text("Stop all") }
                    Spacer(Modifier.width(6.dp))
                    Button(onClick = { editing = TunnelRule() }) { Text("Add rule") }
                }) {
                    ErrorText(err)
                    if (rules.isEmpty()) Empty("No tunnels yet. Example: Local 127.0.0.1:15432 → db.internal:5432 to reach a database behind the server.")
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(rules, key = { it.id }) { r ->
                            val st = states[r.id]
                            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Dot(when (st?.status) { TunnelStatus.ACTIVE -> C.ok; TunnelStatus.STARTING, TunnelStatus.RECONNECTING -> C.warn; TunnelStatus.FAILED -> C.bad; else -> C.muted })
                                    Column(Modifier.weight(1f)) {
                                        Text(r.name.ifBlank { r.type.lowercase().replaceFirstChar { it.uppercase() } + " tunnel" }, fontWeight = FontWeight.Medium)
                                        Text(r.describe(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (st != null) Text("${st.status.name.lowercase()}${if (st.message.isNotBlank()) " — ${st.message}" else ""}${if (st.connections > 0) " · ${st.connections} connection(s)" else ""}",
                                            fontSize = 12.sp, color = if (st.status == TunnelStatus.FAILED) C.bad else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (r.autoStart) Badge("auto-start", C.info)
                                    if (st?.status == TunnelStatus.ACTIVE || st?.status == TunnelStatus.STARTING || st?.status == TunnelStatus.RECONNECTING)
                                        OutlinedButton(onClick = { Graph.tunnels.stop(sel.id, r.id) }) { Text("Stop") }
                                    else Button(onClick = { start(sel, listOf(r)) }) { Text("Start") }
                                    TextButton(onClick = { editing = r }) { Text("Edit") }
                                    TextButton(onClick = {
                                        scope.launch {
                                            if (ConfirmBroker.ask("Delete tunnel", "Delete this tunnel rule?")) {
                                                Graph.tunnels.stop(sel.id, r.id)
                                                Graph.tunnels.saveRules(sel, rules.filter { it.id != r.id })
                                            }
                                        }
                                    }) { Text("Delete", color = C.bad) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    val target = sel
    editing?.let { r ->
        if (target == null) { editing = null; return@let }
        TunnelEditor(r, onDone = { saved ->
            editing = null
            if (saved != null) scope.launch {
                val rules = ConnExtras.of(target).tunnels
                Graph.tunnels.saveRules(target, if (rules.any { it.id == saved.id }) rules.map { if (it.id == saved.id) saved else it } else rules + saved)
            }
        })
    }
}

@Composable
private fun TunnelEditor(r: TunnelRule, onDone: (TunnelRule?) -> Unit) {
    var t by remember { mutableStateOf(r) }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text(if (r.bindPort == 0) "New tunnel" else "Edit tunnel") },
        text = {
            Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(listOf(TunnelRule.LOCAL, TunnelRule.REMOTE, TunnelRule.DYNAMIC), t.type, { t = t.copy(type = it) }) {
                    when (it) { TunnelRule.LOCAL -> "Local (-L)"; TunnelRule.REMOTE -> "Remote (-R)"; else -> "SOCKS5 (-D)" }
                }
                Text(when (t.type) {
                    TunnelRule.LOCAL -> "A port on this PC forwards through the server to a destination the server can reach."
                    TunnelRule.REMOTE -> "A port on the server forwards back to a destination this PC can reach."
                    else -> "A SOCKS5 proxy on this PC; apps using it browse from the server's network."
                }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Field(t.name, { t = t.copy(name = it) }, "Name (optional)")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(t.bindHost, { t = t.copy(bindHost = it.trim()) }, if (t.type == TunnelRule.REMOTE) "Server bind address" else "Listen address", Modifier.weight(2f))
                    IntField(t.bindPort, { t = t.copy(bindPort = it) }, "Listen port", Modifier.weight(1f))
                }
                if (t.type != TunnelRule.DYNAMIC) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(t.destHost, { t = t.copy(destHost = it.trim()) }, "Destination host", Modifier.weight(2f))
                    IntField(t.destPort, { t = t.copy(destPort = it) }, "Destination port", Modifier.weight(1f))
                }
                if (t.bindHost != "127.0.0.1" && t.bindHost != "localhost" && t.type != TunnelRule.REMOTE)
                    Text("Listening on ${t.bindHost} exposes the tunnel to other machines on your network.", color = C.warn, fontSize = 12.sp)
                Toggle("Start automatically with the app", t.autoStart, { t = t.copy(autoStart = it) })
            }
        },
        confirmButton = {
            Button(enabled = t.bindPort in 1..65535 && (t.type == TunnelRule.DYNAMIC || (t.destHost.isNotBlank() && t.destPort in 1..65535)), onClick = { onDone(t) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } })
}
