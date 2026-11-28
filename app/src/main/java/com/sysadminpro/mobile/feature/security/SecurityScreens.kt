package com.sysadminpro.mobile.feature.security

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Inventory
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadminpro.mobile.core.db.AssetEntity
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FindingEntity
import com.sysadminpro.mobile.core.db.FindingStatus
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.db.Severity
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.reports.ReportKind
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ConfirmDialog
import com.sysadminpro.mobile.ui.components.Dropdown
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.KeyValue
import com.sysadminpro.mobile.ui.components.PasswordPrompt
import com.sysadminpro.mobile.ui.components.Pill
import com.sysadminpro.mobile.ui.components.ScrollColumn
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.SeverityChip
import com.sysadminpro.mobile.ui.components.StatTile
import com.sysadminpro.mobile.ui.components.SwitchRow
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import com.sysadminpro.mobile.ui.theme.Critical
import com.sysadminpro.mobile.ui.theme.High
import com.sysadminpro.mobile.ui.theme.Low
import com.sysadminpro.mobile.ui.theme.Medium
import com.sysadminpro.mobile.ui.theme.Mono
import com.sysadminpro.mobile.ui.theme.Online

@Composable
fun SecurityScreen(vm: SecurityViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val assets by vm.assets.collectAsStateWithLifecycle()
    val findings by vm.findings.collectAsStateWithLifecycle()
    val assessments by vm.assessments.collectAsStateWithLifecycle()
    val counts = vm.counts(findings)
    Column {
        AppTopBar("Security", "Authorized assessments only")
        ScrollColumn {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Assessed assets", "${assets.size}", Icons.Filled.Inventory, modifier = Modifier.weight(1f)) { nav.navigate("sec/assets") }
                StatTile("Resolved", "${findings.count { it.status == FindingStatus.RESOLVED }}", Icons.Filled.CheckCircle, Online, Modifier.weight(1f)) { nav.navigate(Routes.findings()) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Critical", "${counts[Severity.CRITICAL]}", Icons.Filled.Warning, Critical, Modifier.weight(1f)) { nav.navigate(Routes.findings()) }
                StatTile("High risk", "${counts[Severity.HIGH]}", Icons.Filled.Warning, High, Modifier.weight(1f)) { nav.navigate(Routes.findings()) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Medium", "${counts[Severity.MEDIUM]}", Icons.Filled.BugReport, Medium, Modifier.weight(1f)) { nav.navigate(Routes.findings()) }
                StatTile("Low", "${counts[Severity.LOW]}", Icons.Filled.BugReport, Low, Modifier.weight(1f)) { nav.navigate(Routes.findings()) }
            }
            SectionCard("Pending remediation") {
                val pending = findings.filter { it.status == FindingStatus.OPEN || it.status == FindingStatus.IN_PROGRESS }
                Text("${pending.size} open · ${findings.count { it.status == FindingStatus.IN_PROGRESS }} in progress · ${findings.count { it.status == FindingStatus.ACCEPTED }} risk-accepted",
                    style = MaterialTheme.typography.bodyMedium)
                pending.sortedBy { Severity.rank(it.severity) }.take(5).forEach { f ->
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        SeverityChip(f.severity); Spacer(Modifier.width(8.dp)); Text(f.title, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            SectionCard("Toolkit") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    NavRow(Icons.Filled.Security, "Run security assessment", "SSH, firewall, auth, patch, RDP, TLS, headers, DNS") { nav.navigate(Routes.runAssessment()) }
                    NavRow(Icons.Filled.Inventory, "Asset inventory & scope", "${assets.size} assets · ${assets.count { it.authorized }} authorized") { nav.navigate("sec/assets") }
                    NavRow(Icons.Filled.BugReport, "Vulnerability management", "Findings, CVE/CVSS, remediation tracking, scanner import") { nav.navigate(Routes.findings()) }
                    NavRow(Icons.AutoMirrored.Filled.Article, "Security report", "Assessment & vulnerability reports") { nav.navigate(Routes.report(ReportKind.VULNS)) }
                }
            }
            SectionCard("Recent assessments") {
                if (assessments.isEmpty()) Text("No assessments yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                assessments.take(8).forEach { a ->
                    Row(Modifier.fillMaxWidth().clickable { nav.navigate("sec/assessment/${a.id}") }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.type, style = MaterialTheme.typography.bodyMedium)
                            Text("${a.target} · ${Fmt.ago(a.createdAt)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        ScoreText(a.score)
                    }
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
fun ScoreText(score: Int) = Text("$score", style = MaterialTheme.typography.titleLarge,
    color = when { score >= 80 -> Online; score >= 50 -> Medium; else -> Critical })

@Composable
private fun NavRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(12.dp))
        Column { Text(title, style = MaterialTheme.typography.bodyLarge); Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

// ---------------- Assets ----------------

@Composable
fun AssetsScreen(vm: SecurityViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val assets by vm.assets.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val conns by vm.connections.collectAsStateWithLifecycle()
    var edit by remember { mutableStateOf<AssetEntity?>(null) }
    var del by remember { mutableStateOf<AssetEntity?>(null) }
    var importMenu by remember { mutableStateOf(false) }
    Scaffold(
        topBar = { AppTopBar("Asset inventory", "${assets.count { it.authorized }} of ${assets.size} authorized", onBack = { nav.popBackStack() }) {
            TextButton(onClick = { importMenu = true }) { Text("From profiles") }
        } },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { edit = AssetEntity(hostname = "") }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add asset") }) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text("Assessments and port audits run only against assets marked authorized. Record who approved the scope.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (assets.isEmpty()) item { EmptyState(Icons.Filled.Inventory, "No assets", "Add hostnames/IPs (or CIDR ranges) you are authorized to assess.") }
            items(assets, key = { it.id }) { a ->
                Card(Modifier.fillMaxWidth().clickable { edit = a }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (a.authorized) Icons.Filled.VerifiedUser else Icons.Filled.Warning, null, tint = if (a.authorized) Online else Medium, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(a.hostname, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            if (a.isDemo) Pill("DEMO", MaterialTheme.colorScheme.error)
                            IconButton(onClick = { nav.navigate("sec/ports/${a.id}") }, enabled = a.authorized) { Icon(Icons.Filled.Lan, "Port audit") }
                            IconButton(onClick = { del = a }) { Icon(Icons.Filled.Delete, "Delete") }
                        }
                        Text(listOfNotNull(a.ip.takeIf { it.isNotBlank() }, a.os.takeIf { it.isNotBlank() }, a.environment.takeIf { it.isNotBlank() }, a.owner.takeIf { it.isNotBlank() }?.let { "owner $it" }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (a.services.isNotBlank()) Text("Exposed: ${a.services}", style = MaterialTheme.typography.bodySmall)
                        Text(if (a.authorized) "Authorized: ${a.authorizationRef} (${Fmt.date(a.authorizedAt)})" else "Not authorized for assessment",
                            style = MaterialTheme.typography.labelSmall, color = if (a.authorized) Online else Medium)
                    }
                }
            }
        }
    }
    edit?.let { a -> AssetDialog(a, folders, onSave = { vm.saveAsset(it); edit = null }, onDismiss = { edit = null }) }
    del?.let { a -> ConfirmDialog("Delete ${a.hostname}?", "The asset is removed from the inventory. Findings are kept.", "Delete", true, { vm.deleteAsset(a) }, { del = null }) }
    if (importMenu) {
        val existing = assets.map { it.hostname.lowercase() }.toSet()
        val candidates = conns.filter { it.host.lowercase() !in existing }
        var picked by remember { mutableStateOf(setOf<Long>()) }
        AlertDialog(onDismissRequest = { importMenu = false }, title = { Text("Add assets from server profiles") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (candidates.isEmpty()) Text("All profiles are already in the inventory.")
                    candidates.forEach { c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(c.id in picked, { picked = if (it) picked + c.id else picked - c.id })
                            Text("${c.name} (${c.host})", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Text("Imported assets start as NOT authorized.", style = MaterialTheme.typography.bodySmall, color = Medium)
                }
            },
            confirmButton = { TextButton(onClick = {
                candidates.filter { it.id in picked }.forEach { c -> vm.saveAsset(AssetEntity(folderId = c.folderId, connectionId = c.id, hostname = c.host, os = c.os, environment = c.environment,
                    expectedPorts = c.port.toString())) }
                importMenu = false
            }) { Text("Add") } },
            dismissButton = { TextButton(onClick = { importMenu = false }) { Text("Cancel") } })
    }
}

@Composable
private fun AssetDialog(a: AssetEntity, folders: List<FolderEntity>, onSave: (AssetEntity) -> Unit, onDismiss: () -> Unit) {
    var host by remember { mutableStateOf(a.hostname) }
    var ip by remember { mutableStateOf(a.ip) }
    var os by remember { mutableStateOf(a.os) }
    var owner by remember { mutableStateOf(a.owner) }
    var env by remember { mutableStateOf(a.environment) }
    var expected by remember { mutableStateOf(a.expectedPorts) }
    var authorized by remember { mutableStateOf(a.authorized) }
    var ref by remember { mutableStateOf(a.authorizationRef) }
    var folder by remember { mutableStateOf(folders.firstOrNull { it.id == a.folderId }) }
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (a.id == 0L) "Add asset" else "Edit asset") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Field(host, { host = it.trim() }, "Hostname")
                Field(ip, { ip = it.trim() }, "IP address or CIDR (optional)")
                Field(os, { os = it }, "Operating system")
                Field(owner, { owner = it }, "Asset owner")
                Field(env, { env = it }, "Environment")
                Field(expected, { expected = it }, "Expected open ports", supporting = "e.g. 22,443 — others are flagged as unexpected")
                Dropdown("Folder", listOf<FolderEntity?>(null) + folders, folder, { it?.name ?: "— none —" }, { folder = it })
                SwitchRow("Authorized for assessment", "I have written permission to test this asset", authorized) { if (it) confirm = true else authorized = false }
                if (authorized) Field(ref, { ref = it }, "Authorization reference", supporting = "Ticket, change ID or approver name")
            }
        },
        confirmButton = { TextButton(enabled = host.isNotBlank() && (!authorized || ref.isNotBlank()), onClick = {
            onSave(a.copy(hostname = host, ip = ip, os = os, owner = owner, environment = env, expectedPorts = expected.replace(" ", ""),
                authorized = authorized, authorizationRef = if (authorized) ref else "", authorizedAt = if (authorized) (a.authorizedAt ?: System.currentTimeMillis()) else null,
                folderId = folder?.id))
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
    if (confirm) ConfirmDialog("Confirm authorization", "Only mark assets you own or have explicit written permission to assess. Unauthorized scanning may be illegal.",
        "I am authorized", false, { authorized = true }, { confirm = false })
}

// ---------------- Run assessment ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RunAssessmentScreen(connId: Long, initialTarget: String, folderId: Long, vm: SecurityViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val conns by vm.connections.collectAsStateWithLifecycle()
    val assets by vm.assets.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val ids by vm.lastAssessmentIds.collectAsStateWithLifecycle()
    val needPw by vm.needPasswordFor.collectAsStateWithLifecycle()
    var conn by remember { mutableStateOf<ConnectionEntity?>(null) }
    LaunchedEffect(conns) { if (conn == null && connId > 0) conn = conns.firstOrNull { it.id == connId } }
    var remote by remember { mutableStateOf(AssessmentTypes.REMOTE.toSet()) }
    var target by remember { mutableStateOf(initialTarget) }
    var port by remember { mutableStateOf("") }
    var network by remember { mutableStateOf(setOf(AssessmentTypes.TLS, AssessmentTypes.HEADERS)) }
    val sshConns = conns.filter { it.type == ConnType.SSH }
    val authorizedHosts = assets.filter { it.authorized }.flatMap { listOf(it.hostname, it.ip) }.filter { it.isNotBlank() }.toSet()

    Column {
        AppTopBar("Security assessment", onBack = { nav.popBackStack() })
        ScrollColumn {
            SectionCard("Credentialed server checks (SSH, Linux)") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dropdown("SSH server profile", listOf<ConnectionEntity?>(null) + sshConns, conn, { it?.let { c -> "${c.name} (${c.host})" } ?: "Select…" }, { conn = it })
                    conn?.let { c -> if (c.host !in authorizedHosts) Text("⚠ ${c.host} is not an authorized asset. Add and authorize it under Asset inventory first.", color = Medium, style = MaterialTheme.typography.bodySmall) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssessmentTypes.REMOTE.forEach { t -> FilterChip(t in remote, { remote = if (t in remote) remote - t else remote + t }, { Text(t.substringBefore(" (").replace(" review", "")) }) }
                    }
                    Text("Read-only commands (sshd -T, ufw/nft/iptables, login.defs, package managers). 'sudo -n' is used when available; nothing is changed on the server.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy && conn != null && remote.isNotEmpty(), modifier = Modifier.fillMaxWidth(), onClick = { conn?.let { vm.runRemote(it, AssessmentTypes.REMOTE.filter { t -> t in remote }) } }) {
                        Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Run server checks")
                    }
                }
            }
            SectionCard("Network checks (no credentials)") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(target, { target = it.trim() }, "Target host / URL / domain")
                    Field(port, { port = it.filter { c -> c.isDigit() } }, "Port (blank = default: 3389 RDP, 443 TLS)")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssessmentTypes.NETWORK.forEach { t -> FilterChip(t in network, { network = if (t in network) network - t else network + t }, { Text(t) }) }
                    }
                    Button(enabled = !busy && target.isNotBlank() && network.isNotEmpty(), modifier = Modifier.fillMaxWidth(),
                        onClick = { vm.runNetwork(AssessmentTypes.NETWORK.filter { it in network }, target, port.toIntOrNull(), folderId.takeIf { it > 0 }) }) {
                        Icon(Icons.Filled.Dns, null); Spacer(Modifier.width(6.dp)); Text("Run network checks")
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            msg?.let { SectionCard { Text(it, style = MaterialTheme.typography.bodyMedium) } }
            if (ids.isNotEmpty()) SectionCard("Results") {
                ids.forEach { id -> TextButton(onClick = { nav.navigate("sec/assessment/$id") }) { Text("View assessment #$id") } }
                OutlinedButton(onClick = { nav.navigate(Routes.report(ReportKind.SECURITY, assessmentId = ids.singleOrNull())) }) { Text("Generate assessment report") }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
    needPw?.let { c -> PasswordPrompt("Password for ${c.name}", "${c.username}@${c.host} — used for this assessment only",
        onSubmit = { vm.needPasswordFor.value = null; vm.runRemote(c, AssessmentTypes.REMOTE.filter { t -> t in remote }, it) }, onDismiss = { vm.needPasswordFor.value = null }) }
}

@Composable
fun AssessmentDetailScreen(id: Long, vm: SecurityViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val list by vm.assessments.collectAsStateWithLifecycle()
    val a = list.firstOrNull { it.id == id }
    Column {
        AppTopBar(a?.type ?: "Assessment", a?.let { "${it.target} · ${Fmt.dateTime(it.createdAt)}" }, onBack = { nav.popBackStack() }) {
            IconButton(onClick = { nav.navigate(Routes.report(ReportKind.SECURITY, assessmentId = id)) }) { Icon(Icons.AutoMirrored.Filled.Article, "Report") }
            if (a != null) IconButton(onClick = { vm.deleteAssessment(a); nav.popBackStack() }) { Icon(Icons.Filled.Delete, "Delete") }
        }
        if (a == null) return@Column
        val checks = remember(a.id) { vm.checks(a) }
        ScrollColumn {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Security score", style = MaterialTheme.typography.labelLarge); Text(a.summary, style = MaterialTheme.typography.bodySmall) }
                    ScoreText(a.score); Text("/100", style = MaterialTheme.typography.bodySmall)
                }
            }
            checks.sortedWith(compareBy({ it.passed }, { Severity.rank(it.severity) })).forEach { c ->
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (c.passed) Icon(Icons.Filled.CheckCircle, null, tint = Online, modifier = Modifier.size(18.dp)) else SeverityChip(c.severity)
                            Spacer(Modifier.width(8.dp)); Text(c.title, style = MaterialTheme.typography.titleSmall)
                        }
                        Text(c.detail, style = Mono, modifier = Modifier.padding(top = 4.dp))
                        if (!c.passed && c.recommendation.isNotBlank()) Text("→ ${c.recommendation}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}

// ---------------- Port audit ----------------

@Composable
fun PortAuditScreen(assetId: Long, vm: SecurityViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val assets by vm.assets.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val ids by vm.lastAssessmentIds.collectAsStateWithLifecycle()
    val asset = assets.firstOrNull { it.id == assetId }
    var spec by remember { mutableStateOf("top") }
    Column {
        AppTopBar("Port & service audit", asset?.hostname, onBack = { nav.popBackStack() })
        if (asset == null) return@Column
        ScrollColumn {
            SectionCard("Scope") {
                KeyValue("Target", asset.ip.ifBlank { asset.hostname })
                KeyValue("Authorization", if (asset.authorized) asset.authorizationRef else "NOT AUTHORIZED")
                KeyValue("Expected ports", asset.expectedPorts.ifBlank { "not defined" })
                KeyValue("Last audit", Fmt.dateTime(asset.lastAuditAt))
            }
            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(spec, { spec = it }, "Ports", supporting = "'top' = ${ServiceCatalog.TOP_PORTS.size} common admin/service ports, or e.g. 1-1024,3389,8080")
                    Text("TCP connect audit with rate limiting and a per-asset cooldown. Banners are read passively.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy && asset.authorized, modifier = Modifier.fillMaxWidth(), onClick = { vm.portAudit(asset, spec) }) { Text("Start audit") }
                }
            }
            progress?.let { p ->
                SectionCard("Progress ${p.done}/${p.total}") {
                    LinearProgressIndicator(progress = { p.done.toFloat() / p.total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    p.open.forEach { r ->
                        Row(Modifier.padding(vertical = 3.dp)) {
                            Text("${r.port}/tcp", style = Mono, modifier = Modifier.width(80.dp))
                            Text(ServiceCatalog.name(r.port, r.banner), style = Mono, modifier = Modifier.weight(1f))
                            ServiceCatalog.risk(r.port)?.let { SeverityChip(it) }
                        }
                    }
                }
            }
            msg?.let { Text(it) }
            ids.firstOrNull()?.let { id -> OutlinedButton(onClick = { nav.navigate("sec/assessment/$id") }) { Text("View findings") } }
            Spacer(Modifier.height(60.dp))
        }
    }
}

// ---------------- Findings ----------------

@Composable
fun FindingsScreen(folderId: Long?, vm: SecurityViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val all by vm.findings.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val cve by vm.cve.collectAsStateWithLifecycle()
    var sevFilter by remember { mutableStateOf(setOf<String>()) }
    var statusFilter by remember { mutableStateOf(setOf(FindingStatus.OPEN, FindingStatus.IN_PROGRESS)) }
    var query by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf<FindingEntity?>(null) }
    var cveDialog by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.import(uri, folderId) }
    val list = all.filter { (folderId == null || it.folderId == folderId) && (sevFilter.isEmpty() || it.severity in sevFilter) &&
        (statusFilter.isEmpty() || it.status in statusFilter) && (query.isBlank() || it.title.contains(query, true) || it.cve.contains(query, true) || it.target.contains(query, true)) }
        .sortedWith(compareBy({ Severity.rank(it.severity) }, { -(it.cvss ?: 0.0) }))

    Scaffold(topBar = {
        AppTopBar("Vulnerabilities", "${list.size} shown", onBack = { nav.popBackStack() }) {
            IconButton(onClick = { cveDialog = true }) { Icon(Icons.Filled.Search, "CVE lookup") }
            IconButton(onClick = { picker.launch(arrayOf("*/*")) }) { Icon(Icons.Filled.UploadFile, "Import scan") }
            IconButton(onClick = { nav.navigate(Routes.report(ReportKind.VULNS, folderId)) }) { Icon(Icons.AutoMirrored.Filled.Article, "Report") }
        }
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 80.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search title, CVE, host") }, singleLine = true, leadingIcon = { Icon(Icons.Filled.Search, null) })
            }
            item {
                Row(Modifier.horizontalScrollSafe(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Severity.ALL.forEach { s -> FilterChip(s in sevFilter, { sevFilter = if (s in sevFilter) sevFilter - s else sevFilter + s }, { Text(s.lowercase().replaceFirstChar { it.uppercase() }) }) }
                }
            }
            item {
                Row(Modifier.horizontalScrollSafe(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FindingStatus.ALL.forEach { s -> FilterChip(s in statusFilter, { statusFilter = if (s in statusFilter) statusFilter - s else statusFilter + s }, { Text(s.replace('_', ' ').lowercase()) }) }
                }
            }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            msg?.let { m -> item { Text(m, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) } }
            if (list.isEmpty()) item { EmptyState(Icons.Filled.BugReport, "No findings", "Run assessments or import Nessus (.nessus), OpenVAS/Greenbone XML, CSV or JSON scan results.") }
            items(list, key = { it.id }) { f ->
                Card(Modifier.fillMaxWidth().clickable { detail = f }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SeverityChip(f.severity); Spacer(Modifier.width(8.dp))
                            if (f.cvss != null) { Text("CVSS ${f.cvss}", style = MaterialTheme.typography.labelSmall); Spacer(Modifier.width(8.dp)) }
                            Pill(f.status.replace('_', ' '), if (f.status == FindingStatus.RESOLVED) Online else MaterialTheme.colorScheme.primary)
                        }
                        Text(f.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                        Text(listOfNotNull(f.target.takeIf { it.isNotBlank() }, f.cve.takeIf { it.isNotBlank() }, f.source).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    detail?.let { f ->
        var note by remember(f.id) { mutableStateOf(f.statusNote) }
        var status by remember(f.id) { mutableStateOf(f.status) }
        AlertDialog(onDismissRequest = { detail = null }, title = { Text(f.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row { SeverityChip(f.severity); Spacer(Modifier.width(8.dp)); f.cvss?.let { Text("CVSS $it") } }
                    KeyValue("Target", f.target); if (f.cve.isNotBlank()) KeyValue("CVE", f.cve)
                    KeyValue("Source", f.source); KeyValue("Found", Fmt.dateTime(f.createdAt))
                    if (f.resolvedAt != null) KeyValue("Resolved", Fmt.dateTime(f.resolvedAt))
                    if (f.description.isNotBlank()) Text(f.description, style = MaterialTheme.typography.bodySmall)
                    if (f.recommendation.isNotBlank()) Text("Remediation: ${f.recommendation}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Dropdown("Remediation status", FindingStatus.ALL, status, { it.replace('_', ' ') }, { status = it })
                    Field(note, { note = it }, "Status note", singleLine = false)
                }
            },
            confirmButton = { TextButton(onClick = { vm.setStatus(f, status, note); detail = null }) { Text("Save") } },
            dismissButton = { Row {
                TextButton(onClick = { vm.deleteFinding(f); detail = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { detail = null }) { Text("Close") }
            } })
    }

    if (cveDialog) {
        var id by remember { mutableStateOf("") }
        var target by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { cveDialog = false; vm.cve.value = null }, title = { Text("CVE lookup (NVD)") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Field(id, { id = it.uppercase().trim() }, "CVE ID, e.g. CVE-2024-3094")
                    Button(onClick = { vm.lookupCve(id) }, enabled = !busy && id.isNotBlank()) { Text("Look up") }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    cve?.let { c ->
                        Row { SeverityChip(c.severity); Spacer(Modifier.width(8.dp)); Text("CVSS ${c.cvss ?: "n/a"} · ${c.published.take(10)}") }
                        Text(c.description, style = MaterialTheme.typography.bodySmall)
                        Field(target, { target = it }, "Affected host (to track as finding)")
                        OutlinedButton(onClick = { vm.addCveFinding(c, target, folderId) }) { Text("Track as finding") }
                    }
                    ErrorText(msg?.takeIf { it.startsWith("CVE lookup failed") })
                }
            },
            confirmButton = { TextButton(onClick = { cveDialog = false; vm.cve.value = null }) { Text("Close") } })
    }
}

@Composable
private fun Modifier.horizontalScrollSafe(): Modifier = this.then(Modifier.horizontalScroll(rememberScrollState()))
