package desk.ui

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.*
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.security.AssessmentTypes
import com.sysadminpro.mobile.feature.security.CheckResult
import com.sysadminpro.mobile.feature.security.NvdCve
import com.sysadminpro.mobile.feature.security.ServiceCatalog
import com.sysadminpro.mobile.feature.ssh.NeedsPasswordException
import desk.Graph
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

private val sevOrder = listOf(Severity.CRITICAL, Severity.HIGH, Severity.MEDIUM, Severity.LOW, Severity.INFO)

@Composable
fun SecurityScreen() {
    var tab by remember { mutableStateOf(0) }
    val tabs = listOf("Findings", "Assets & scope", "Run assessment", "Assessments", "Import scan", "CVE lookup")
    Page("Security", "Authorised assessments, port audits, findings and vulnerability tracking") {
        TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
            tabs.forEachIndexed { i, t -> Tab(selected = i == tab, onClick = { tab = i }, text = { Text(t) }) }
        }
        Spacer(Modifier.height(12.dp))
        when (tab) {
            0 -> FindingsTab()
            1 -> AssetsTab()
            2 -> RunTab()
            3 -> AssessmentsTab()
            4 -> ImportTab()
            else -> CveTab()
        }
    }
}

@Composable
private fun FindingsTab() {
    val scope = rememberCoroutineScope()
    val findings by Graph.db.findings().observeAll().collectAsState(emptyList())
    var sev by remember { mutableStateOf("ALL") }
    var status by remember { mutableStateOf("OPEN_ANY") }
    var open by remember { mutableStateOf<FindingEntity?>(null) }
    val shown = findings.filter { (sev == "ALL" || it.severity == sev) && (status == "ALL" || (status == "OPEN_ANY" && it.status != FindingStatus.RESOLVED) || it.status == status) }
        .sortedWith(compareBy<FindingEntity> { sevOrder.indexOf(it.severity) }.thenByDescending { it.createdAt })
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        sevOrder.forEach { s ->
            val n = findings.count { it.severity == s && it.status != FindingStatus.RESOLVED }
            Panel(Modifier.width(130.dp)) { Text(s.lowercase().replaceFirstChar { it.uppercase() }, color = sevColor(s), fontSize = 12.sp); Text("$n", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Choice(listOf("ALL") + sevOrder, sev, { sev = it }) { if (it == "ALL") "All severities" else it.lowercase() }
        Choice(listOf("OPEN_ANY", FindingStatus.OPEN, FindingStatus.IN_PROGRESS, FindingStatus.ACCEPTED, FindingStatus.RESOLVED, "ALL"), status, { status = it }) {
            when (it) { "OPEN_ANY" -> "Unresolved"; "ALL" -> "Any status"; else -> it.lowercase().replace('_', ' ') }
        }
    }
    Spacer(Modifier.height(10.dp))
    if (shown.isEmpty()) Empty("No findings. Run an assessment or import a Nessus/OpenVAS scan.")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(shown, key = { it.id }) { f ->
            Panel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Badge(f.severity, sevColor(f.severity))
                    Column(Modifier.weight(1f)) {
                        Text(f.title, fontWeight = FontWeight.Medium)
                        Text(listOf(f.target, f.cve, f.cvss?.let { "CVSS $it" } ?: "", f.source, Fmt.date(f.createdAt)).filter { it.isNotBlank() }.joinToString("  ·  "),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Badge(f.status.lowercase().replace('_', ' '), if (f.status == FindingStatus.RESOLVED) C.ok else C.muted)
                    TextButton(onClick = { open = f }) { Text("Details") }
                }
            }
        }
    }
    open?.let { f ->
        var note by remember(f) { mutableStateOf(f.statusNote) }
        var st by remember(f) { mutableStateOf(f.status) }
        AlertDialog(onDismissRequest = { open = null }, title = { Text(f.title) }, text = {
            Column(Modifier.width(620.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KV(listOf("Severity" to f.severity, "Target" to f.target, "CVE" to f.cve.ifBlank { "—" }, "CVSS" to (f.cvss?.toString() ?: "—"), "Source" to f.source, "Found" to Fmt.dateTime(f.createdAt)), 120)
                if (f.description.isNotBlank()) { Text("Description", fontWeight = FontWeight.SemiBold); Text(f.description, fontSize = 13.sp) }
                if (f.recommendation.isNotBlank()) { Text("Recommendation", fontWeight = FontWeight.SemiBold); Text(f.recommendation, fontSize = 13.sp) }
                Text("Status", fontWeight = FontWeight.SemiBold)
                Choice(listOf(FindingStatus.OPEN, FindingStatus.IN_PROGRESS, FindingStatus.ACCEPTED, FindingStatus.RESOLVED), st, { st = it }) { it.lowercase().replace('_', ' ') }
                Field(note, { note = it }, "Note (who, ticket, reason for accepting the risk…)", singleLine = false, minLines = 2)
            }
        }, confirmButton = { Button(onClick = { scope.launch { Graph.security.setStatus(f, st, note); open = null } }) { Text("Save") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { scope.launch { if (ConfirmBroker.ask("Delete finding", "Delete this finding?")) { Graph.db.findings().delete(f.id); open = null } } }) { Text("Delete", color = C.bad) }
                    TextButton(onClick = { open = null }) { Text("Close") }
                }
            })
    }
}

@Composable
private fun AssetsTab() {
    val scope = rememberCoroutineScope()
    val assets by Graph.db.assets().observeAll().collectAsState(emptyList())
    var editing by remember { mutableStateOf<AssetEntity?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Assessments and port audits only run against hosts listed here and marked authorised.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Button(onClick = { editing = AssetEntity(hostname = "") }) { Text("Add asset") }
    }
    Spacer(Modifier.height(10.dp))
    if (assets.isEmpty()) Empty("No assets yet.")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(assets, key = { it.id }) { a ->
            Panel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Dot(if (a.authorized) C.ok else C.warn)
                    Column(Modifier.weight(1f)) {
                        Text(a.hostname + if (a.ip.isNotBlank() && a.ip != a.hostname) "  (${a.ip})" else "", fontWeight = FontWeight.Medium)
                        Text(listOf(a.os, a.environment, a.owner, if (a.services.isNotBlank()) "services: ${a.services}" else "", "last audit ${Fmt.ago(a.lastAuditAt)}").filter { it.isNotBlank() }.joinToString("  ·  "),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    }
                    Badge(if (a.authorized) "authorised" else "not authorised", if (a.authorized) C.ok else C.warn)
                    TextButton(onClick = { editing = a }) { Text("Edit") }
                    TextButton(onClick = { scope.launch { if (ConfirmBroker.ask("Delete asset", "Delete ${a.hostname}?")) Graph.db.assets().delete(a.id) } }) { Text("Delete", color = C.bad) }
                }
            }
        }
    }
    editing?.let { a ->
        var e by remember(a) { mutableStateOf(a) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (a.id == 0L) "New asset" else a.hostname) }, text = {
            Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(e.hostname, { e = e.copy(hostname = it.trim()) }, "Hostname", Modifier.weight(1f))
                    Field(e.ip, { e = e.copy(ip = it.trim()) }, "IP or CIDR range", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(e.os, { e = e.copy(os = it) }, "OS", Modifier.weight(1f))
                    Field(e.environment, { e = e.copy(environment = it) }, "Environment", Modifier.weight(1f))
                    Field(e.owner, { e = e.copy(owner = it) }, "Owner", Modifier.weight(1f))
                }
                Field(e.expectedPorts, { e = e.copy(expectedPorts = it) }, "Expected open ports (e.g. 22,443)")
                Toggle("I am authorised to assess this host", e.authorized, { e = e.copy(authorized = it, authorizedAt = if (it) System.currentTimeMillis() else null) })
                Field(e.authorizationRef, { e = e.copy(authorizationRef = it) }, "Authorisation reference (ticket, contract, approver)")
            }
        }, confirmButton = {
            Button(enabled = e.hostname.isNotBlank(), onClick = {
                scope.launch { if (e.id == 0L) Graph.db.assets().insert(e) else Graph.db.assets().update(e); editing = null }
            }) { Text("Save") }
        }, dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } })
    }
}

@Composable
private fun RunTab() {
    val scope = rememberCoroutineScope()
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    val assets by Graph.db.assets().observeAll().collectAsState(emptyList())
    var conn by remember { mutableStateOf<ConnectionEntity?>(null) }
    var remoteTypes by remember { mutableStateOf(AssessmentTypes.REMOTE.toSet()) }
    var netType by remember { mutableStateOf(AssessmentTypes.TLS) }
    var netTarget by remember { mutableStateOf("") }
    var asset by remember { mutableStateOf<AssetEntity?>(null) }
    var ports by remember { mutableStateOf("1-1024") }
    var busy by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun runRemote(c: ConnectionEntity, pw: String? = null) {
        scope.launch {
            busy = "Running checks on ${c.name}…"; error = null; result = null
            try {
                if (!Graph.vault.ensureUnlockedFor(c.credentialId)) throw IllegalStateException("Vault is locked")
                val ids = Graph.security.runRemote(c, remoteTypes.toList(), pw)
                result = "${ids.size} assessment(s) saved — see the Assessments and Findings tabs."
            } catch (e: NeedsPasswordException) {
                busy = null
                val p = PasswordBroker.ask("Sign in to ${c.name}", "Password for ${c.username}@${c.host}") ?: return@launch
                runRemote(c, p); return@launch
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            busy = null
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        busy?.let { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(it) } }
        ErrorText(error)
        result?.let { Text(it, color = C.ok) }
        Panel(Modifier.fillMaxWidth(), title = "Server configuration review (over SSH, read-only commands)") {
            Picker("Server", conns.filter { it.type == ConnType.SSH }, conn, { "${it.name} (${it.host})" }, { conn = it }, Modifier.width(420.dp))
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssessmentTypes.REMOTE.forEach { t -> FilterChip(t in remoteTypes, { remoteTypes = if (t in remoteTypes) remoteTypes - t else remoteTypes + t }, label = { Text(t) }) }
            }
            Spacer(Modifier.height(8.dp))
            Button(enabled = busy == null && conn != null && remoteTypes.isNotEmpty(), onClick = { conn?.let { runRemote(it) } }) { Text("Run review") }
        }
        Panel(Modifier.fillMaxWidth(), title = "Network security checks") {
            Choice(AssessmentTypes.NETWORK, netType, { netType = it })
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(netTarget, { netTarget = it }, when (netType) { AssessmentTypes.HEADERS -> "URL"; AssessmentTypes.DNS -> "Domain"; else -> "host[:port]" }, Modifier.width(380.dp))
                Button(enabled = busy == null && netTarget.isNotBlank(), onClick = {
                    scope.launch {
                        busy = "Running $netType…"; error = null; result = null
                        try {
                            val t = netTarget.trim()
                            val port = t.substringAfterLast(':', "").toIntOrNull()?.takeIf { netType != AssessmentTypes.HEADERS && !t.contains("://") }
                            val host = if (port != null) t.substringBeforeLast(':') else t
                            Graph.security.runNetwork(netType, host, port, null)
                            result = "Assessment saved."
                        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                        busy = null
                    }
                }) { Text("Run check") }
            }
        }
        Panel(Modifier.fillMaxWidth(), title = "Port & service audit") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Picker("Asset", assets.filter { it.authorized }, asset, { it.hostname }, { asset = it }, Modifier.width(300.dp))
                Field(ports, { ports = it }, "Ports", Modifier.width(220.dp))
                Button(enabled = busy == null && asset != null, onClick = {
                    val a = asset ?: return@Button
                    scope.launch {
                        busy = "Auditing ${a.hostname}…"; error = null; result = null
                        try {
                            val list = ServiceCatalog.parsePorts(ports)
                            Graph.security.portAudit(a, list) { p -> busy = "Auditing ${a.hostname}: ${p.done}/${p.total} ports, ${p.open.size} open" }
                            result = "Port audit saved."
                        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                        busy = null
                    }
                }) { Text("Start audit") }
            }
            if (assets.none { it.authorized }) Text("Mark an asset as authorised on the Assets tab first.", fontSize = 12.sp, color = C.warn)
        }
    }
}

@Composable
private fun AssessmentsTab() {
    val scope = rememberCoroutineScope()
    val list by Graph.db.assessments().observeAll().collectAsState(emptyList())
    var open by remember { mutableStateOf<AssessmentEntity?>(null) }
    if (list.isEmpty()) Empty("No assessments yet.")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(list, key = { it.id }) { a ->
            Panel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${a.score}", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = when { a.score >= 85 -> C.ok; a.score >= 60 -> C.warn; else -> C.bad }, modifier = Modifier.width(50.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${a.type} — ${a.target}", fontWeight = FontWeight.Medium)
                        Text("${a.summary}  ·  ${Fmt.dateTime(a.createdAt)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { open = a }) { Text("Results") }
                    TextButton(onClick = { scope.launch { if (ConfirmBroker.ask("Delete assessment", "Delete this assessment?")) Graph.db.assessments().delete(a.id) } }) { Text("Delete", color = C.bad) }
                }
            }
        }
    }
    open?.let { a ->
        val checks = remember(a) { runCatching { Json { ignoreUnknownKeys = true }.decodeFromString<List<CheckResult>>(a.detailJson) }.getOrDefault(emptyList()) }
        AlertDialog(onDismissRequest = { open = null }, title = { Text("${a.type} — score ${a.score}") }, text = {
            Column(Modifier.width(700.dp).heightIn(max = 600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                checks.forEach { c ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Badge(if (c.passed) "PASS" else c.severity, if (c.passed) C.ok else sevColor(c.severity))
                        Column {
                            Text("${c.category}: ${c.title}", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            if (c.detail.isNotBlank()) Text(c.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!c.passed && c.recommendation.isNotBlank()) Text("→ ${c.recommendation}", fontSize = 12.sp)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { open = null }) { Text("Close") } })
    }
}

@Composable
private fun ImportTab() {
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth(), title = "Import vulnerability scan") {
        Text("Supports Nessus (.nessus), OpenVAS / Greenbone XML reports, and CSV or JSON exports. Duplicates are skipped.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Button(enabled = !busy, onClick = {
            val f = chooseFile("Choose scan file").firstOrNull() ?: return@Button
            scope.launch {
                busy = true; error = null; msg = null
                try {
                    val r = Graph.security.importScan(Uri.fromFile(f), null)
                    msg = "${r.source}: ${r.findings} finding(s) on ${r.hosts} host(s) imported, ${r.skipped} duplicate(s) skipped."
                } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                busy = false
            }
        }) { Text(if (busy) "Importing…" else "Choose file…") }
        msg?.let { Text(it, color = C.ok, modifier = Modifier.padding(top = 8.dp)) }
        ErrorText(error)
    }
}

@Composable
private fun CveTab() {
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf("") }
    var cve by remember { mutableStateOf<NvdCve?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(id, { id = it }, "CVE ID (e.g. CVE-2024-3094)", Modifier.width(320.dp))
        Button(enabled = !busy && id.isNotBlank(), onClick = {
            scope.launch {
                busy = true; error = null; cve = null
                try { cve = Graph.security.lookupCve(id) } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                busy = false
            }
        }) { Text(if (busy) "Looking up…" else "Look up in NVD") }
    }
    ErrorText(error)
    cve?.let { c ->
        Spacer(Modifier.height(10.dp))
        Panel(Modifier.fillMaxWidth(), title = c.id, trailing = { Badge("${c.severity} ${c.cvss ?: ""}", sevColor(c.severity)) }) {
            Text(c.description, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            Text("Published ${c.published}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            c.references.forEach { Text(it, fontSize = 12.sp, color = C.info) }
        }
    }
}
