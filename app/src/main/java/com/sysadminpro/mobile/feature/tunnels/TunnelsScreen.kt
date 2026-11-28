package com.sysadminpro.mobile.feature.tunnels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.TunnelRule
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.PasswordPrompt
import com.sysadminpro.mobile.ui.components.ScrollColumn
import com.sysadminpro.mobile.ui.components.SwitchRow
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TunnelsViewModel @Inject constructor(private val db: AppDatabase, val tunnels: TunnelManager,
    private val vault: com.sysadminpro.mobile.core.security.VaultRepository) : ViewModel() {
    val connection = MutableStateFlow<ConnectionEntity?>(null)
    val error = MutableStateFlow<String?>(null)
    val needPassword = MutableStateFlow<List<TunnelRule>?>(null)
    fun load(id: Long) = viewModelScope.launch { connection.value = db.connections().get(id) }
    fun rules() = connection.value?.let { ConnExtras.of(it).tunnels }.orEmpty()

    fun save(rules: List<TunnelRule>) = viewModelScope.launch {
        val c = connection.value ?: return@launch
        tunnels.saveRules(c, rules)
        connection.value = db.connections().get(c.id)
    }

    fun start(rules: List<TunnelRule>, password: String? = null) {
        val c = connection.value ?: return
        error.value = null
        viewModelScope.launch {
            if (!vault.ensureUnlockedFor(c.credentialId)) { error.value = "Unlock the credential vault to start tunnels."; return@launch }
            tunnels.start(c, rules, password) { e -> if (e == "PASSWORD_REQUIRED") needPassword.value = rules else error.value = e }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TunnelsScreen(connId: Long, vm: TunnelsViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    LaunchedEffect(connId) { vm.load(connId) }
    val c by vm.connection.collectAsStateWithLifecycle()
    val groups by vm.tunnels.groups.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val needPw by vm.needPassword.collectAsStateWithLifecycle()
    val group = groups[connId]
    val emptyStates = remember { MutableStateFlow(emptyMap<String, TunnelState>()) }
    val states by (group?.states ?: emptyStates).collectAsState()
    var editing by remember { mutableStateOf<TunnelRule?>(null) }
    val rules = c?.let { ConnExtras.of(it).tunnels }.orEmpty()

    Scaffold(
        topBar = { AppTopBar("Port forwarding", c?.let { "${it.name} · ${it.username}@${it.host}" }, onBack = { nav.popBackStack() }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { editing = TunnelRule(bindPort = 0) }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add rule") }) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            ScrollColumn {
                Text("Local (-L): reach a service behind the server from this device. Remote (-R): expose a service reachable from this device on the server. " +
                    "Dynamic (-D): a SOCKS5 proxy on this device that exits through the server — set it in apps that support SOCKS proxies.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ErrorText(error)
                if (rules.isEmpty()) EmptyState(Icons.Filled.SwapHoriz, "No forwarding rules", "Add a local, remote or SOCKS5 rule. Rules are saved with this SSH profile.")
                else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.start(rules) }) { Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Start all") }
                        OutlinedButton(onClick = { vm.tunnels.stopAll(connId) }) { Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(4.dp)); Text("Stop all") }
                    }
                }
                rules.forEach { r ->
                    val st = states[r.id] ?: TunnelState(TunnelStatus.STOPPED)
                    val on = st.status == TunnelStatus.ACTIVE || st.status == TunnelStatus.STARTING || st.status == TunnelStatus.RECONNECTING
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(Modifier.size(10.dp), shape = CircleShape, color = when (st.status) {
                                TunnelStatus.ACTIVE -> Color(0xFF22C55E); TunnelStatus.STARTING, TunnelStatus.RECONNECTING -> Color(0xFFEAB308)
                                TunnelStatus.FAILED -> Color(0xFFEF4444); else -> MaterialTheme.colorScheme.outline
                            }) {}
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.name.ifBlank { r.type.lowercase().replaceFirstChar { it.uppercase() } + " forward" }, style = MaterialTheme.typography.titleSmall)
                                Text(r.describe(), style = MaterialTheme.typography.bodySmall)
                                Text(st.status.name.lowercase().replaceFirstChar { it.uppercase() } + if (st.message.isNotBlank() && st.message != r.describe()) " · ${st.message}" else "",
                                    style = MaterialTheme.typography.labelSmall, color = if (st.status == TunnelStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = on, onCheckedChange = { if (it) vm.start(listOf(r)) else vm.tunnels.stop(connId, r.id) })
                            IconButton(onClick = { editing = r }, enabled = !on) { Icon(Icons.Filled.Edit, "Edit") }
                            IconButton(onClick = { vm.save(rules.filterNot { it.id == r.id }) }, enabled = !on) { Icon(Icons.Filled.Delete, "Delete") }
                        }
                    }
                }
                Spacer(Modifier.padding(40.dp))
            }
        }
    }

    editing?.let { r -> RuleDialog(r, onDismiss = { editing = null }, onSave = { nr ->
        editing = null
        vm.save(if (rules.any { it.id == nr.id }) rules.map { if (it.id == nr.id) nr else it } else rules + nr)
    }) }
    needPw?.let { pending ->
        PasswordPrompt("SSH password", "${c?.username}@${c?.host}\nUsed for this tunnel connection only.",
            onSubmit = { pw -> vm.needPassword.value = null; vm.start(pending, pw) }, onDismiss = { vm.needPassword.value = null })
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun RuleDialog(rule: TunnelRule, onDismiss: () -> Unit, onSave: (TunnelRule) -> Unit) {
    var r by remember { mutableStateOf(rule) }
    var bindPort by remember { mutableStateOf(if (rule.bindPort > 0) rule.bindPort.toString() else "") }
    var destPort by remember { mutableStateOf(if (rule.destPort > 0) rule.destPort.toString() else "") }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Forwarding rule") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(TunnelRule.LOCAL to "Local", TunnelRule.REMOTE to "Remote", TunnelRule.DYNAMIC to "SOCKS5").forEachIndexed { i, (k, l) ->
                        SegmentedButton(selected = r.type == k, onClick = { r = r.copy(type = k) }, shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(l) }
                    }
                }
                Field(r.name, { r = r.copy(name = it) }, "Name (optional)")
                Row {
                    Field(r.bindHost, { r = r.copy(bindHost = it.trim()) }, if (r.type == TunnelRule.REMOTE) "Server bind address" else "Listen address", Modifier.weight(1.4f))
                    Spacer(Modifier.width(6.dp))
                    Field(bindPort, { bindPort = it.filter(Char::isDigit).take(5) }, if (r.type == TunnelRule.REMOTE) "Server port" else "Local port", Modifier.weight(1f), keyboard = KeyboardType.Number)
                }
                if (r.type != TunnelRule.DYNAMIC) Row {
                    Field(r.destHost, { r = r.copy(destHost = it.trim()) }, if (r.type == TunnelRule.REMOTE) "Target host (from this device)" else "Target host (from server)", Modifier.weight(1.4f))
                    Spacer(Modifier.width(6.dp))
                    Field(destPort, { destPort = it.filter(Char::isDigit).take(5) }, "Target port", Modifier.weight(1f), keyboard = KeyboardType.Number)
                }
                if (r.bindHost != "127.0.0.1" && r.bindHost != "localhost" && r.type != TunnelRule.REMOTE)
                    Text("Listening on ${r.bindHost} exposes the tunnel to other devices on your network.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (r.type == TunnelRule.REMOTE) Text("Binding to non-loopback addresses on the server requires GatewayPorts in sshd_config.", style = MaterialTheme.typography.bodySmall)
                SwitchRow("Start with the session", "Start automatically when tunnels for this profile are started", r.autoStart) { r = r.copy(autoStart = it) }
                ErrorText(err)
            }
        },
        confirmButton = { TextButton(onClick = {
            val bp = bindPort.toIntOrNull(); val dp = destPort.toIntOrNull()
            err = when {
                bp == null || bp !in 1..65535 -> "Enter a listen port 1–65535"
                r.type != TunnelRule.DYNAMIC && (r.destHost.isBlank() || dp == null || dp !in 1..65535) -> "Enter the target host and port"
                else -> null
            }
            if (err == null) onSave(r.copy(bindPort = bp!!, destPort = dp ?: 0))
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
