package com.sysadminpro.mobile.feature.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.ActivityEntity
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.DiagnosticEntity
import com.sysadminpro.mobile.core.db.FindingStatus
import com.sysadminpro.mobile.core.db.ReportEntity
import com.sysadminpro.mobile.core.db.Severity
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.core.work.StatusChecker
import com.sysadminpro.mobile.feature.rdp.RdpManager
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ScrollColumn
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.StatTile
import com.sysadminpro.mobile.ui.components.StatusDot
import com.sysadminpro.mobile.ui.nav.LocalLaunch
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import com.sysadminpro.mobile.ui.theme.Critical
import com.sysadminpro.mobile.ui.theme.High
import com.sysadminpro.mobile.ui.theme.Low
import com.sysadminpro.mobile.ui.theme.Medium
import com.sysadminpro.mobile.ui.theme.Offline
import com.sysadminpro.mobile.ui.theme.Online
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DashState(
    val folders: Int = 0, val ssh: Int = 0, val rdp: Int = 0, val active: Int = 0,
    val online: Int = 0, val offline: Int = 0, val unknown: Int = 0,
    val recent: List<ConnectionEntity> = emptyList(), val favorites: List<ConnectionEntity> = emptyList(),
    val diagnostics: List<DiagnosticEntity> = emptyList(), val activity: List<ActivityEntity> = emptyList(),
    val reports: List<ReportEntity> = emptyList(), val sev: Map<String, Int> = emptyMap(), val resolved: Int = 0,
    val assets: Int = 0, val avgLatency: Long? = null,
)

@HiltViewModel
class DashboardViewModel @Inject constructor(
    db: AppDatabase, ssh: SshManager, rdp: RdpManager, vnc: com.sysadminpro.mobile.feature.vnc.VncManager, private val checker: StatusChecker,
) : ViewModel() {
    val checking = MutableStateFlow(false)
    private val base = combine(db.folders().observeAll(), db.connections().observeAll(), ssh.sessions, rdp.sessions, vnc.sessions) { f, c, s, r, v ->
        DashState(
            folders = f.size, ssh = c.count { it.type in ConnType.SHELL }, rdp = c.count { it.type in ConnType.DESKTOP }, active = s.size + r.size + v.size,
            online = c.count { it.lastStatus == "ONLINE" }, offline = c.count { it.lastStatus == "OFFLINE" }, unknown = c.count { it.lastStatus == "UNKNOWN" },
            recent = c.filter { it.lastConnectedAt != null }.sortedByDescending { it.lastConnectedAt }.take(5),
            favorites = c.filter { it.favorite }.take(8),
            avgLatency = c.mapNotNull { it.lastLatencyMs }.takeIf { it.isNotEmpty() }?.average()?.toLong(),
        )
    }
    val state = combine(base, db.diagnostics().observeRecent(5), db.activity().observeRecent(8), db.reports().observeAll(),
        combine(db.findings().observeAll(), db.assets().observeAll()) { a, b -> a to b }) { b, d, a, r, fa ->
        val (findings, assets) = fa
        val open = findings.filter { it.status != FindingStatus.RESOLVED }
        b.copy(diagnostics = d, activity = a, reports = r.take(5), sev = Severity.ALL.associateWith { s -> open.count { it.severity == s } },
            resolved = findings.count { it.status == FindingStatus.RESOLVED }, assets = assets.size)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DashState())

    fun refresh() { viewModelScope.launch { checking.value = true; try { checker.checkAll() } finally { checking.value = false } } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(vm: DashboardViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val checking by vm.checking.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val launch = LocalLaunch.current
    Column {
        AppTopBar("SysAdmin Mobile Pro", "Mobile operations center") {
            IconButton(onClick = { vm.refresh() }) { if (checking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Filled.Refresh, "Check status") }
        }
        ScrollColumn {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("SSH connections", "${s.ssh}", Icons.Filled.Terminal, modifier = Modifier.weight(1f)) { nav.navigate("folders") }
                StatTile("RDP connections", "${s.rdp}", Icons.Filled.Computer, MaterialTheme.colorScheme.tertiary, Modifier.weight(1f)) { nav.navigate("folders") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Active sessions", "${s.active}", Icons.Filled.Timeline, MaterialTheme.colorScheme.secondary, Modifier.weight(1f)) { nav.navigate("terminal") }
                StatTile("Saved profiles", "${s.ssh + s.rdp}", Icons.Filled.Folder, MaterialTheme.colorScheme.primary, Modifier.weight(1f)) { nav.navigate("folders") }
            }
            SectionCard("Server status overview") {
                val total = (s.online + s.offline + s.unknown).coerceAtLeast(1)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusLegend("Online", s.online, Online); Spacer(Modifier.width(16.dp))
                    StatusLegend("Offline", s.offline, Offline); Spacer(Modifier.width(16.dp))
                    StatusLegend("Unchecked", s.unknown, MaterialTheme.colorScheme.outline)
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { s.online.toFloat() / total }, modifier = Modifier.fillMaxWidth(), color = Online, trackColor = Offline.copy(alpha = 0.35f))
                Spacer(Modifier.height(6.dp))
                Text("${s.folders} folders · avg TCP latency ${s.avgLatency?.let { "$it ms" } ?: "—"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionCard("Security assessment summary", action = { TextButton(onClick = { nav.navigate("security") }) { Text("Open") } }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SevCount("Critical", s.sev[Severity.CRITICAL] ?: 0, Critical, Modifier.weight(1f))
                    SevCount("High", s.sev[Severity.HIGH] ?: 0, High, Modifier.weight(1f))
                    SevCount("Medium", s.sev[Severity.MEDIUM] ?: 0, Medium, Modifier.weight(1f))
                    SevCount("Low", s.sev[Severity.LOW] ?: 0, Low, Modifier.weight(1f))
                }
                Spacer(Modifier.height(6.dp))
                Text("${s.assets} assessed assets · ${s.resolved} resolved", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionCard("Quick tools") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = { nav.navigate(Routes.tool("tool/ping")) }, label = { Text("Ping") }, leadingIcon = { Icon(Icons.Filled.NetworkPing, null) })
                    AssistChip(onClick = { nav.navigate(Routes.tool("tool/traceroute")) }, label = { Text("Traceroute") }, leadingIcon = { Icon(Icons.Filled.Route, null) })
                    AssistChip(onClick = { nav.navigate(Routes.tool("tool/mtr")) }, label = { Text("MTR") }, leadingIcon = { Icon(Icons.Filled.Timeline, null) })
                    AssistChip(onClick = { nav.navigate(Routes.tool("tool/dns")) }, label = { Text("DNS") }, leadingIcon = { Icon(Icons.Filled.Dns, null) })
                    AssistChip(onClick = { nav.navigate("connections") }, label = { Text("Connections") }, leadingIcon = { Icon(Icons.Filled.Lan, null) })
                    AssistChip(onClick = { nav.navigate(Routes.tool("tool/ports")) }, label = { Text("Port test") }, leadingIcon = { Icon(Icons.Filled.Lan, null) })
                    AssistChip(onClick = { nav.navigate(Routes.runAssessment()) }, label = { Text("Assess") }, leadingIcon = { Icon(Icons.Filled.Shield, null) })
                    AssistChip(onClick = { nav.navigate("reports") }, label = { Text("Reports") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Article, null) })
                }
            }
            if (s.favorites.isNotEmpty()) SectionCard("Favorite servers") { s.favorites.forEach { ConnRow(it) { launch(it) } } }
            SectionCard("Recent connections") {
                if (s.recent.isEmpty()) Text("No connections yet. Add servers under Folders.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                s.recent.forEach { ConnRow(it) { launch(it) } }
            }
            SectionCard("Network performance · recent diagnostics", action = { TextButton(onClick = { nav.navigate("tools") }) { Text("Tools") } }) {
                if (s.diagnostics.isEmpty()) Text("Run ping, traceroute or MTR to see results here.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                s.diagnostics.forEach { d ->
                    Row(Modifier.fillMaxWidth().clickable { nav.navigate("diag/${d.id}") }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(when (d.tool) { "PING" -> Icons.Filled.NetworkPing; "TRACEROUTE" -> Icons.Filled.Route; "MTR" -> Icons.Filled.Timeline; else -> Icons.Filled.Dns }, null,
                            tint = if (d.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${d.tool} · ${d.target}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(d.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(Fmt.ago(d.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            SectionCard("Recent reports", action = { TextButton(onClick = { nav.navigate("reports") }) { Text("All") } }) {
                if (s.reports.isEmpty()) Text("No reports generated yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                s.reports.forEach { r ->
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.Article, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(10.dp))
                        Text("${r.title} (${r.format})", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Fmt.ago(r.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            SectionCard("Recent activity", action = { TextButton(onClick = { nav.navigate(Routes.activity()) }) { Text("All") } }) {
                s.activity.forEachIndexed { i, a ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (a.status == "FAILURE") Icons.Filled.BugReport else Icons.Filled.History, null, Modifier.size(16.dp),
                            tint = if (a.status == "FAILURE") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Text(a.message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(Fmt.ago(a.timestamp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(80.dp))
        }
    }
}

@Composable
private fun StatusLegend(label: String, n: Int, c: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).padding(0.dp)) { androidx.compose.foundation.Canvas(Modifier.size(10.dp)) { drawCircle(c) } }
        Spacer(Modifier.width(6.dp)); Text("$n $label", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SevCount(label: String, n: Int, c: Color, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$n", style = MaterialTheme.typography.headlineSmall, color = c)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ConnRow(c: ConnectionEntity, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (c.type == ConnType.SSH) Icons.Filled.Terminal else Icons.Filled.Computer, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                if (c.favorite) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Star, null, Modifier.size(14.dp), tint = Medium) }
            }
            Text("${c.type} · ${if (c.username.isNotBlank()) c.username + "@" else ""}${c.host}:${c.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        StatusDot(c.lastStatus)
    }
}
