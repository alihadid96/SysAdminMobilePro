package com.sysadminpro.mobile.feature.connections

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.files.TransferManager
import com.sysadminpro.mobile.feature.rdp.RdpManager
import com.sysadminpro.mobile.feature.rdp.RdpState
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.feature.ssh.SshState
import com.sysadminpro.mobile.feature.tunnels.TunnelManager
import com.sysadminpro.mobile.feature.vnc.VncManager
import com.sysadminpro.mobile.feature.vnc.VncState
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.horizontalScrollCompat
import com.sysadminpro.mobile.ui.nav.LocalLaunch
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectionManagerViewModel @Inject constructor(
    private val db: AppDatabase,
    val ssh: SshManager, val vnc: VncManager, val rdp: RdpManager, val tunnels: TunnelManager, val transfers: TransferManager,
) : ViewModel() {
    val connections = db.connections().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val folders = db.folders().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun favorite(c: ConnectionEntity) = viewModelScope.launch { db.connections().update(c.copy(favorite = !c.favorite)) }
}

private val FILTERS = listOf("All", "Favorites") + ConnType.ALL

/** One place for every saved profile and every live session, tunnel and transfer. */
@Composable
fun ConnectionManagerScreen(vm: ConnectionManagerViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val launch = LocalLaunch.current
    val conns by vm.connections.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val term by vm.ssh.sessions.collectAsStateWithLifecycle()
    val vncs by vm.vnc.sessions.collectAsStateWithLifecycle()
    val rdps by vm.rdp.sessions.collectAsStateWithLifecycle()
    val groups by vm.tunnels.groups.collectAsStateWithLifecycle()
    val transfers by vm.transfers.items.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    val folderNames = folders.associate { it.id to it.name }

    val q = query.trim().lowercase()
    val matches = conns.filter { c ->
        (filter == "All" || (filter == "Favorites" && c.favorite) || c.type == filter) &&
            (q.isEmpty() || listOf(c.name, c.host, c.username, c.tags, c.environment, c.os, folderNames[c.folderId].orEmpty()).any { it.lowercase().contains(q) })
    }
    val activeTransfers = transfers.count { it.state.value.active }
    val tunnelCount = groups.values.sumOf { it.running.size }

    Column(Modifier.fillMaxSize()) {
        AppTopBar("Connections", "${conns.size} saved · ${term.size + vncs.size + rdps.size} live sessions", onBack = { nav.popBackStack() })
        LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 80.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search name, host, user, tag, folder") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true, shape = RoundedCornerShape(24.dp))
                Row(Modifier.horizontalScrollCompat().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FILTERS.forEach { f -> FilterChip(filter == f, { filter = f }, label = { Text(if (f in ConnType.ALL) ConnType.label(f) else f) }) }
                }
            }
            if (term.isNotEmpty() || vncs.isNotEmpty() || rdps.isNotEmpty() || tunnelCount > 0 || activeTransfers > 0) {
                item { Header("Active") }
                items(term, key = { "t" + it.id }) { s ->
                    val st by s.state.collectAsState()
                    val note by s.note.collectAsState()
                    LiveRow(Icons.Filled.Terminal, s.connection.name, "${ConnType.label(s.protocol)} · ${s.connection.host}" + (note?.let { " · $it" } ?: ""),
                        statusColor(st is SshState.Connected, st is SshState.Connecting), stateText(st),
                        onOpen = { nav.navigate("terminal?sessionId=${s.id}") },
                        onReconnect = if (st !is SshState.Connected) ({ vm.ssh.reconnect(s) }) else null,
                        onClose = { vm.ssh.close(s) })
                }
                items(vncs, key = { "v" + it.id }) { s ->
                    val st by s.state.collectAsState()
                    val qual by s.quality.collectAsState()
                    LiveRow(Icons.Filled.Computer, s.connection.name, "VNC · ${s.connection.host} · ${qual.label}", statusColor(st is VncState.Connected, st is VncState.Connecting),
                        when (st) { is VncState.Connected -> "Connected"; is VncState.Connecting -> "Connecting"; is VncState.Failed -> "Failed"; else -> "Disconnected" },
                        onOpen = { nav.navigate("vnc/${s.id}") }, onReconnect = if (st !is VncState.Connected) ({ vm.vnc.reconnect(s) }) else null, onClose = { vm.vnc.close(s) })
                }
                items(rdps, key = { "r" + it.id }) { s ->
                    val st by s.state.collectAsState()
                    LiveRow(Icons.Filled.Computer, s.connection.name, "RDP · ${s.connection.host}", statusColor(st is RdpState.Connected, st is RdpState.Connecting),
                        if (st is RdpState.Connected) "Connected" else st.javaClass.simpleName,
                        onOpen = { nav.navigate("rdp/${s.id}") }, onReconnect = null, onClose = { vm.rdp.close(s) })
                }
                groups.values.filter { it.running.isNotEmpty() }.forEach { g ->
                    item(key = "g" + g.connection.id) {
                        LiveRow(Icons.Filled.SwapHoriz, g.connection.name, "${g.running.size} tunnel(s) active", statusColor(g.client?.isConnected == true, false), "Tunnels",
                            onOpen = { nav.navigate("tunnels/${g.connection.id}") }, onReconnect = null, onClose = { vm.tunnels.stopAll(g.connection.id) })
                    }
                }
                if (activeTransfers > 0) item {
                    LiveRow(Icons.Filled.UploadFile, "File transfers", "$activeTransfers running or queued", Color(0xFF22D3EE), "SFTP",
                        onOpen = { transfers.firstOrNull()?.state?.value?.connectionId?.let { nav.navigate("files/$it") } }, onReconnect = null, onClose = null)
                }
            }
            val recent = conns.filter { it.lastConnectedAt != null }.sortedByDescending { it.lastConnectedAt }.take(5)
            if (q.isEmpty() && filter == "All" && recent.isNotEmpty()) {
                item { Header("Recent") }
                items(recent, key = { "rc" + it.id }) { c -> ProfileRow(c, folderNames[c.folderId], { launch(c) }, { vm.favorite(c) }) { nav.navigate(Routes.editConnection(c.folderId, c.type, c.id)) } }
            }
            matches.groupBy { it.folderId }.toSortedMap(compareBy<Long>({ folderNames[it]?.lowercase() ?: "" }, { it })).forEach { (fid, list) ->
                item(key = "f$fid") { Header(folderNames[fid] ?: "Folder", Icons.Filled.Folder) { nav.navigate(Routes.folder(fid)) } }
                items(list.sortedWith(compareByDescending<ConnectionEntity> { it.favorite }.thenBy { it.name.lowercase() }), key = { "c" + it.id }) { c ->
                    ProfileRow(c, null, { launch(c) }, { vm.favorite(c) }) { nav.navigate(Routes.editConnection(c.folderId, c.type, c.id)) }
                }
            }
            if (matches.isEmpty()) item { Text(if (conns.isEmpty()) "No saved connections yet. Create a folder and add servers." else "No matches.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

private fun statusColor(connected: Boolean, connecting: Boolean) = when { connected -> Color(0xFF22C55E); connecting -> Color(0xFFEAB308); else -> Color(0xFFEF4444) }
private fun stateText(s: SshState) = when (s) { is SshState.Connected -> "Connected"; is SshState.Connecting -> "Connecting"; is SshState.Failed -> "Failed"; is SshState.Disconnected -> "Disconnected" }

@Composable
private fun Header(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).let { if (onClick != null) it.clickable(onClick = onClick) else it }, verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(6.dp)) }
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun LiveRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, color: Color, status: String,
                    onOpen: () -> Unit, onReconnect: (() -> Unit)?, onClose: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp)).clickable(onClick = onOpen).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Surface(Modifier.size(10.dp), shape = CircleShape, color = color) {}
        Spacer(Modifier.width(10.dp))
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$status · $sub", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        IconButton(onClick = onOpen) { Icon(Icons.Filled.OpenInNew, "Open") }
        if (onReconnect != null) IconButton(onClick = onReconnect) { Icon(Icons.Filled.Refresh, "Reconnect") }
        if (onClose != null) IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close") }
    }
}

@Composable
private fun ProfileRow(c: ConnectionEntity, folder: String?, onConnect: () -> Unit, onFavorite: () -> Unit, onEdit: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp)).clickable(onClick = onConnect).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(if (c.type in ConnType.SHELL) Icons.Filled.Terminal else Icons.Filled.Computer, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(c.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${ConnType.label(c.type)} · ${if (c.username.isNotBlank()) c.username + "@" else ""}${c.host}:${c.port}" +
                (folder?.let { " · $it" } ?: "") + (c.lastConnectedAt?.let { " · ${Fmt.ago(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onFavorite) { Icon(if (c.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite", tint = if (c.favorite) Color(0xFFEAB308) else MaterialTheme.colorScheme.onSurfaceVariant) }
        IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Edit") }
    }
}
