package desk.ui

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.BuildConfig
import com.sysadminpro.mobile.core.db.*
import com.sysadminpro.mobile.core.security.DeviceAuth
import com.sysadminpro.mobile.core.util.AppPaths
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.backup.ImportPreview
import com.sysadminpro.mobile.feature.reports.ReportFormat
import com.sysadminpro.mobile.feature.reports.ReportKind
import com.sysadminpro.mobile.feature.reports.ReportRequest
import com.sysadminpro.mobile.feature.terminal.TermThemes
import desk.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ------------------------------------------------------------------ Dashboard

@Composable
fun DashboardScreen() {
    val scope = rememberCoroutineScope()
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    val folders by Graph.db.folders().observeAll().collectAsState(emptyList())
    val findings by Graph.db.findings().observeAll().collectAsState(emptyList())
    val activity by Graph.db.activity().observeRecent(12).collectAsState(emptyList())
    val ssh by Graph.ssh.sessions.collectAsState()
    val vnc by Graph.vnc.sessions.collectAsState()
    val tunnels by Graph.tunnels.groups.collectAsState()
    val online by Graph.network.online.collectAsState()
    val open = findings.filter { it.status != FindingStatus.RESOLVED }
    Page("Dashboard", "SysAdmin Pro for Windows · ${if (online) "online — ${Graph.network.describe()}" else "offline"}") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Connections", "${conns.size}", "${conns.count { it.lastStatus == "ONLINE" }} online", Modifier.weight(1f))
            Stat("Folders", "${folders.size}", "", Modifier.weight(1f))
            Stat("Open sessions", "${ssh.size + vnc.size}", "${ssh.size} terminal · ${vnc.size} VNC", Modifier.weight(1f))
            Stat("Active tunnels", "${tunnels.size}", "servers with tunnels", Modifier.weight(1f))
            Stat("Open findings", "${open.size}", "${open.count { it.severity == Severity.CRITICAL || it.severity == Severity.HIGH }} critical/high", Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "Quick connect") {
                val quick = conns.sortedWith(compareByDescending<ConnectionEntity> { it.favorite }.thenByDescending { it.lastConnectedAt ?: 0 }).take(12)
                if (quick.isEmpty()) {
                    Text("No connections yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp)); Button(onClick = { Nav.go(Screen.CONNECTIONS) }) { Text("Add your first server") }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(quick, key = { it.id }) { c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Dot(statusColor(c.lastStatus)); Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text((if (c.favorite) "★ " else "") + c.name, fontWeight = FontWeight.Medium)
                                Text("${ConnType.label(c.type)} · ${c.host}:${c.port}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            OutlinedButton(onClick = { scope.launch { Launcher.open(c) } }) { Text("Connect") }
                        }
                    }
                }
            }
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "Recent activity", trailing = { TextButton(onClick = { Nav.go(Screen.ACTIVITY) }) { Text("All") } }) {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(activity, key = { it.id }) { a -> ActivityRow(a) }
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, sub: String, modifier: Modifier) {
    Panel(modifier) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        if (sub.isNotBlank()) Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActivityRow(a: ActivityEntity) {
    BoxWithConstraints {
        if (maxWidth < 640.dp) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(top = 5.dp)) { Dot(statusColor(a.status), 8) }
                Column {
                    Text("${Fmt.dateTime(a.timestamp)} · ${a.type.lowercase().replace('_', ' ')}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(a.message, fontSize = 13.sp, maxLines = 2)
                }
            }
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(statusColor(a.status), 8)
            Text(Fmt.dateTime(a.timestamp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(120.dp))
            Text(a.type.lowercase().replace('_', ' '), fontSize = 12.sp, color = C.primary, modifier = Modifier.width(150.dp))
            Text(a.message, fontSize = 13.sp, maxLines = 2, modifier = Modifier.weight(1f))
        }
    }
}

// ------------------------------------------------------------------ Activity

@Composable
fun ActivityScreen() {
    val list by Graph.db.activity().observeRecent(2000).collectAsState(emptyList())
    var type by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    val shown = list.filter { (type == null || it.type == type) && (q.isBlank() || it.message.contains(q, true) || it.server.contains(q, true)) }
    Page("Activity log", "Connections, transfers, diagnostics, vault and backup events", actions = {
        OutlinedButton(onClick = {
            val f = chooseFile("Export activity", save = true, defaultName = "activity_${com.sysadminpro.mobile.core.util.AppFiles.stamp()}.csv").firstOrNull() ?: return@OutlinedButton
            f.writeText("time,type,status,server,message\n" + shown.joinToString("\n") { a ->
                listOf(Fmt.dateTimeSec(a.timestamp), a.type, a.status, a.server, a.message).joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }
            })
            Toasts.show("Exported ${shown.size} events")
        }) { Text("Export CSV") }
    }) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Field(q, { q = it }, "Search", Modifier.width(300.dp))
            Picker("Type", listOf<String?>(null) + ActivityType.ALL, type, { it?.lowercase()?.replace('_', ' ') ?: "All" }, { type = it }, Modifier.width(260.dp))
        }
        Spacer(Modifier.height(10.dp))
        Panel(Modifier.fillMaxSize()) {
            if (shown.isEmpty()) Empty("No events.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) { items(shown, key = { it.id }) { ActivityRow(it) } }
        }
    }
}

// ------------------------------------------------------------------ Reports

@Composable
fun ReportsScreen() {
    val scope = rememberCoroutineScope()
    val reports by Graph.db.reports().observeAll().collectAsState(emptyList())
    val folders by Graph.db.folders().observeAll().collectAsState(emptyList())
    val conns by Graph.db.connections().observeAll().collectAsState(emptyList())
    val s = Graph.settings.value
    val kinds = listOf(ReportKind.COMBINED, ReportKind.FOLDER, ReportKind.INVENTORY, ReportKind.SSH, ReportKind.RDP, ReportKind.PING, ReportKind.TRACEROUTE,
        ReportKind.MTR, ReportKind.PORTS, ReportKind.SECURITY, ReportKind.VULNS)
    var kind by remember { mutableStateOf(ReportKind.COMBINED) }
    var title by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf<FolderEntity?>(null) }
    var conn by remember { mutableStateOf<ConnectionEntity?>(null) }
    var formats by remember { mutableStateOf(setOf(ReportFormat.PDF)) }
    var summary by remember { mutableStateOf("") }
    var signature by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val needsConn = kind == ReportKind.SSH || kind == ReportKind.RDP

    Page("Reports", "PDF, Excel, CSV, JSON and HTML reports with your company branding") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "New report") {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Picker("Type", kinds, kind, { it }, { kind = it }, Modifier.fillMaxWidth())
                    Field(title, { title = it }, "Title", placeholder = kind)
                    Picker("Folder", listOf<FolderEntity?>(null) + folders, folder, { it?.name ?: "All folders" }, { folder = it }, Modifier.fillMaxWidth())
                    if (needsConn) Picker("Connection", conns.filter { if (kind == ReportKind.RDP) it.type == ConnType.RDP else it.type in ConnType.SHELL },
                        conn, { it.name }, { conn = it }, Modifier.fillMaxWidth())
                    Text("Formats", fontSize = 13.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReportFormat.ALL.forEach { f -> FilterChip(f in formats, { formats = if (f in formats) formats - f else formats + f }, label = { Text(f, softWrap = false) }) }
                    }
                    Field(summary, { summary = it }, "Executive summary (optional)", singleLine = false, minLines = 3)
                    Toggle("Include signature block", signature, { signature = it })
                    Text("Company: ${s.companyName.ifBlank { "—" }} · Author: ${s.reportAuthor.ifBlank { "—" }} (change in Settings)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ErrorText(error)
                    Button(enabled = !busy && formats.isNotEmpty() && (!needsConn || conn != null), onClick = {
                        scope.launch {
                            busy = true; error = null
                            try {
                                val files = Graph.reports.generate(ReportRequest(kind = kind, formats = formats, title = title.ifBlank { kind }, folderId = folder?.id,
                                    connectionId = conn?.id, executiveSummary = summary, includeSignature = signature, company = s.companyName, author = s.reportAuthor))
                                Toasts.show("${files.size} file(s) created")
                                files.firstOrNull()?.let { Graph.files.open(it) }
                            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                            busy = false
                        }
                    }) { Text(if (busy) "Generating…" else "Generate") }
                }
            }
            Panel(Modifier.weight(1.2f).fillMaxHeight(), title = "Generated reports", trailing = {
                TextButton(onClick = { Graph.files.reveal(Graph.files.reportsDir(null)) }) { Text("Open folder") }
            }) {
                if (reports.isEmpty()) Empty("No reports yet.")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(reports, key = { it.id }) { r ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Badge(r.format, C.primary)
                            Column(Modifier.weight(1f)) {
                                Text(r.title, fontWeight = FontWeight.Medium, maxLines = 1)
                                Text("${r.kind} · ${Fmt.bytes(r.sizeBytes)} · ${Fmt.dateTime(r.createdAt)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            IconButton(onClick = { Graph.files.open(File(r.filePath)) }) { Icon(Icons.Default.OpenInNew, "Open") }
                            IconButton(onClick = { Graph.files.reveal(File(r.filePath)) }) { Icon(Icons.Default.FolderOpen, "Show in Explorer") }
                            IconButton(onClick = { scope.launch { if (ConfirmBroker.ask("Delete report", "Delete ${r.title}?")) { File(r.filePath).delete(); Graph.db.reports().delete(r.id) } } }) {
                                Icon(Icons.Default.Delete, "Delete", tint = C.bad)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Backup

@Composable
fun BackupScreen() {
    val scope = rememberCoroutineScope()
    val folders by Graph.db.folders().observeAll().collectAsState(emptyList())
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var pw by remember { mutableStateOf("") }
    var logs by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<ImportPreview?>(null) }
    var importPw by remember { mutableStateOf("") }
    var merge by remember { mutableStateOf(true) }
    var prefs by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val roots = folders.filter { f -> f.parentId == null || folders.none { it.id == f.parentId } }

    Page("Backup & restore", "Compatible with SysAdmin Mobile Pro backups (Android ↔ Windows). Passwords and keys are never exported.") {
        ErrorText(error)
        msg?.let { Text(it, color = C.ok) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel(Modifier.weight(1f), title = "Export") {
                Text("Folders to include", fontSize = 13.sp)
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    roots.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f.id in selected, { selected = if (it) selected + f.id else selected - f.id })
                            Text(f.name)
                        }
                    }
                }
                TextButton(onClick = { selected = roots.map { it.id }.toSet() }) { Text("Select all") }
                Field(pw, { pw = it }, "Encrypt with password (recommended)", password = true)
                Toggle("Include terminal logs (requires a password)", logs, { logs = it })
                Spacer(Modifier.height(8.dp))
                Button(enabled = !busy && selected.isNotEmpty(), onClick = {
                    val f = chooseFile("Save backup", save = true, defaultName = "SysAdminPro_backup_${com.sysadminpro.mobile.core.util.AppFiles.stamp()}.sapb").firstOrNull() ?: return@Button
                    scope.launch {
                        busy = true; error = null; msg = null
                        try { msg = Graph.backup.export(selected.toList(), Uri.fromFile(f), pw.ifEmpty { null }?.toCharArray(), logs && pw.isNotEmpty()) + " → ${f.absolutePath}" }
                        catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                        busy = false
                    }
                }) { Text("Export backup…") }
            }
            Panel(Modifier.weight(1f), title = "Import") {
                Field(importPw, { importPw = it }, "Backup password (if encrypted)", password = true)
                Spacer(Modifier.height(8.dp))
                Button(enabled = !busy, onClick = {
                    val f = chooseFile("Open backup").firstOrNull() ?: return@Button
                    scope.launch {
                        busy = true; error = null; msg = null
                        try {
                            val u = Uri.fromFile(f)
                            if (Graph.backup.isEncrypted(u) && importPw.isEmpty()) throw IllegalArgumentException("This backup is encrypted — enter its password first")
                            preview = Graph.backup.preview(u, importPw.ifEmpty { null }?.toCharArray())
                        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                        busy = false
                    }
                }) { Text("Choose backup file…") }
                preview?.let { p ->
                    Spacer(Modifier.height(10.dp))
                    KV(listOf("Created" to Fmt.dateTime(p.metadata.createdAt), "App version" to p.metadata.appVersion, "Folders" to "${p.metadata.folders.size}",
                        "SSH profiles" to "${p.ssh}", "RDP profiles" to "${p.rdp}", "Reports" to "${p.reports}", "Terminal logs" to "${p.logs}",
                        "Duplicates" to p.duplicates.size.toString()), 140)
                    p.warnings.forEach { Text("⚠ $it", color = C.warn, fontSize = 12.sp) }
                    Toggle("Merge into existing folders with the same name", merge, { merge = it })
                    Toggle("Also restore preferences", prefs, { prefs = it })
                    Button(enabled = !busy, onClick = {
                        scope.launch {
                            busy = true
                            try {
                                val r = Graph.backup.restore(p, merge, prefs)
                                msg = "Restored ${r.folders} folder(s) and ${r.profiles} profile(s); ${r.skippedDuplicates} duplicate(s) skipped." +
                                    if (r.secretsToReenter.isNotEmpty()) " Re-enter passwords for: ${r.secretsToReenter.joinToString(", ")}" else ""
                                preview = null
                            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                            busy = false
                        }
                    }) { Text("Restore") }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Vault

@Composable
fun VaultScreen() {
    val scope = rememberCoroutineScope()
    val creds by Graph.db.credentials().observeAll().collectAsState(emptyList())
    val hosts by Graph.db.knownHosts().observeAll().collectAsState(emptyList())
    val unlocked by Graph.vault.unlocked.collectAsState()
    var editing by remember { mutableStateOf<CredentialEntity?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    Page("Credential vault", if (Graph.vault.hardwareBound()) "Secrets are encrypted with AES-256-GCM; the key is protected by Windows (DPAPI) for your account" else "Secrets are encrypted with AES-256-GCM",
        actions = {
            if (unlocked) OutlinedButton(onClick = { Graph.vault.lock() }) { Text("Lock") }
            else Button(onClick = { scope.launch { Graph.vault.unlock() } }) { Text("Unlock") }
            Button(onClick = {
                scope.launch { if (Graph.vault.isUnlocked() || Graph.vault.unlock()) editing = CredentialEntity(name = "", type = "PASSWORD") }
            }) { Text("Add credential") }
        }) {
        ErrorText(error)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
            Panel(Modifier.weight(1.4f).fillMaxHeight(), title = "Credentials (${creds.size})") {
                if (creds.isEmpty()) Empty("No saved credentials. Passwords entered on a connection are stored here.")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(creds, key = { it.id }) { c ->
                        val due = c.rotateDays > 0 && System.currentTimeMillis() - c.lastRotatedAt > c.rotateDays * 86_400_000L
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Badge(c.type.lowercase().replace('_', ' '), C.primary)
                            Column(Modifier.weight(1f)) {
                                Text(c.name, fontWeight = FontWeight.Medium)
                                Text("${c.username.ifBlank { "—" }} · rotated ${Fmt.ago(c.lastRotatedAt)} · used ${Fmt.ago(c.lastUsedAt)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (due) Badge("rotate", C.warn)
                            TextButton(onClick = {
                                scope.launch {
                                    try {
                                        if (!Graph.vault.isUnlocked() && !Graph.vault.unlock()) return@launch
                                        copyText(Graph.vault.reveal(c.id).secret); Toasts.show("Secret copied — clipboard clears in 30 s")
                                        kotlinx.coroutines.delay(30_000); if (clipboardText() != null) copyText("")
                                    } catch (e: Exception) { error = e.message }
                                }
                            }) { Text("Copy") }
                            TextButton(onClick = { scope.launch { if (Graph.vault.isUnlocked() || Graph.vault.unlock()) editing = c } }) { Text("Edit") }
                            TextButton(onClick = {
                                scope.launch {
                                    val used = Graph.db.connections().byCredential(c.id)
                                    if (ConfirmBroker.ask("Delete credential", "Delete '${c.name}'?" + if (used.isNotEmpty()) " ${used.size} connection(s) use it and will ask for a password instead." else "")) {
                                        used.forEach { Graph.db.connections().update(it.copy(credentialId = null)) }
                                        Graph.vault.delete(c.id)
                                    }
                                }
                            }) { Text("Delete", color = C.bad) }
                        }
                    }
                }
            }
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "Trusted SSH host keys (${hosts.size})") {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(hosts, key = { "${it.host}:${it.port}" }) { h ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${h.host}:${h.port}", fontWeight = FontWeight.Medium)
                                Text("${h.keyType}  ${h.fingerprint}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { scope.launch { Graph.db.knownHosts().delete(h) } }) { Text("Forget") }
                        }
                    }
                }
            }
        }
    }
    editing?.let { c ->
        var e by remember(c) { mutableStateOf(c) }
        var secret by remember(c) { mutableStateOf("") }
        var pass by remember(c) { mutableStateOf("") }
        var err by remember(c) { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (c.id == 0L) "New credential" else "Edit ${c.name}") }, text = {
            Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(listOf("PASSWORD", "PRIVATE_KEY", "RDP", "API_TOKEN"), e.type, { e = e.copy(type = it) }) { it.lowercase().replace('_', ' ') }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(e.name, { e = e.copy(name = it) }, "Name", Modifier.weight(1f))
                    Field(e.username, { e = e.copy(username = it) }, "Username", Modifier.weight(1f))
                }
                if (e.type == "PRIVATE_KEY") {
                    Field(secret, { secret = it }, if (c.id == 0L) "Private key" else "New private key (leave empty to keep)", singleLine = false, minLines = 4)
                    OutlinedButton(onClick = { chooseFile("Choose private key").firstOrNull()?.let { secret = runCatching { it.readText() }.getOrDefault("") } }) { Text("Load key file…") }
                    Field(pass, { pass = it }, "Passphrase", password = true)
                } else Field(secret, { secret = it }, if (c.id == 0L) "Secret" else "New secret (leave empty to keep)", password = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IntField(e.rotateDays, { e = e.copy(rotateDays = it) }, "Rotation reminder (days, 0 = off)", Modifier.weight(1f))
                }
                Toggle("Require Windows Hello / vault password to use", e.requireAuth, { e = e.copy(requireAuth = it) })
                ErrorText(err)
            }
        }, confirmButton = {
            Button(enabled = e.name.isNotBlank() && (c.id != 0L || secret.isNotEmpty()), onClick = {
                scope.launch {
                    try { Graph.vault.save(e, secret.ifEmpty { null }, if (e.type == "PRIVATE_KEY") pass else null); editing = null }
                    catch (ex: Exception) { err = ex.message ?: ex.javaClass.simpleName }
                }
            }) { Text("Save") }
        }, dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } })
    }
}

// ------------------------------------------------------------------ Settings

@Composable
fun SettingsScreen() {
    val s by Graph.settings.state.collectAsState()
    fun up(b: (com.sysadminpro.mobile.core.prefs.Settings) -> com.sysadminpro.mobile.core.prefs.Settings) = Graph.settings.update(b)
    var newPw by remember { mutableStateOf("") }
    var pwMsg by remember { mutableStateOf<String?>(null) }
    Page("Settings", "Version ${BuildConfig.VERSION_NAME} · data folder ${AppPaths.home.absolutePath}", actions = {
        OutlinedButton(onClick = { Graph.files.reveal(File(AppPaths.home, "settings.json")) }) { Text("Open data folder") }
    }) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Panel(Modifier.fillMaxWidth(), title = "Appearance & terminal") {
                    Choice(listOf("dark", "light", "system"), s.theme, { v -> up { it.copy(theme = v) } }) { it.replaceFirstChar { c -> c.uppercase() } }
                    Spacer(Modifier.height(8.dp))
                    Picker("Default terminal theme", TermThemes.all.map { it.name }, s.termTheme, { it }, { v -> up { it.copy(termTheme = v) } }, Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IntField(s.termFontSize, { v -> up { it.copy(termFontSize = v.coerceIn(8, 32)) } }, "Font size", Modifier.weight(1f))
                        IntField(s.scrollback, { v -> up { it.copy(scrollback = v.coerceIn(100, 100_000)) } }, "Scrollback lines", Modifier.weight(1f))
                    }
                }
                Panel(Modifier.fillMaxWidth(), title = "Security") {
                    IntField(s.vaultAutoLockMin, { v -> up { it.copy(vaultAutoLockMin = v) } }, "Vault auto-lock (minutes, 0 = never)")
                    IntField(s.sessionTimeoutMin, { v -> up { it.copy(sessionTimeoutMin = v) } }, "Disconnect idle sessions after (minutes, 0 = never)")
                    Toggle("Lock the vault when the window is minimised", s.lockOnBackground, { v -> up { it.copy(lockOnBackground = v) } })
                    Spacer(Modifier.height(8.dp))
                    Text(if (AuthBroker.helloAvailable) "Windows Hello is available on this PC." else "Windows Hello is not set up — the vault password is used.", fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Field(newPw, { newPw = it }, if (DeviceAuth.hasPassword()) "Change vault password" else "Set vault password", Modifier.weight(1f), password = true)
                        val scope = rememberCoroutineScope()
                        Button(enabled = newPw.length >= 8, onClick = {
                            scope.launch {
                                if (Graph.vault.isUnlocked() || Graph.vault.unlock()) { DeviceAuth.setPassword(newPw.toCharArray()); newPw = ""; pwMsg = "Vault password saved" }
                            }
                        }) { Text("Save") }
                    }
                    pwMsg?.let { Text(it, color = C.ok, fontSize = 12.sp) }
                }
                Panel(Modifier.fillMaxWidth(), title = "Connections") {
                    Toggle("Reconnect dropped sessions automatically", s.autoReconnect, { v -> up { it.copy(autoReconnect = v) } })
                    IntField(s.reconnectAttempts, { v -> up { it.copy(reconnectAttempts = v.coerceIn(1, 50)) } }, "Reconnect attempts")
                    Toggle("Keep the PC awake while sessions are open", s.keepScreenOn, { v -> up { it.copy(keepScreenOn = v) } })
                    Toggle("Notify when a session is interrupted", s.interruptionAlerts, { v -> up { it.copy(interruptionAlerts = v) } })
                    Toggle("Notify when transfers finish", s.transferNotifications, { v -> up { it.copy(transferNotifications = v) } })
                    Toggle("Sync clipboard with VNC sessions", s.vncClipboardSync, { v -> up { it.copy(vncClipboardSync = v) } })
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Panel(Modifier.fillMaxWidth(), title = "Reports & branding") {
                    Field(s.companyName, { v -> up { it.copy(companyName = v) } }, "Company name")
                    Field(s.reportAuthor, { v -> up { it.copy(reportAuthor = v) } }, "Report author")
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (s.logoPath.isBlank()) "No logo" else File(s.logoPath).name, Modifier.weight(1f), fontSize = 13.sp)
                        OutlinedButton(onClick = {
                            val f = chooseFile("Choose logo (PNG/JPG)").firstOrNull() ?: return@OutlinedButton
                            val dst = File(Graph.files.brandingDir(), "logo." + f.extension.lowercase().ifBlank { "png" })
                            f.copyTo(dst, overwrite = true); up { it.copy(logoPath = dst.absolutePath) }
                        }) { Text("Choose logo…") }
                        if (s.logoPath.isNotBlank()) TextButton(onClick = { up { it.copy(logoPath = "") } }) { Text("Remove") }
                    }
                }
                Panel(Modifier.fillMaxWidth(), title = "Network tools & audits") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IntField(s.pingCount, { v -> up { it.copy(pingCount = v.coerceIn(1, 1000)) } }, "Ping count", Modifier.weight(1f))
                        Field(s.dnsServer, { v -> up { it.copy(dnsServer = v.trim()) } }, "DNS server (blank = system)", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IntField(s.maxPortsPerAudit, { v -> up { it.copy(maxPortsPerAudit = v.coerceIn(1, 65535)) } }, "Max ports per audit", Modifier.weight(1f))
                        IntField(s.auditConcurrency, { v -> up { it.copy(auditConcurrency = v.coerceIn(1, 64)) } }, "Audit concurrency", Modifier.weight(1f))
                        IntField(s.auditCooldownSec, { v -> up { it.copy(auditCooldownSec = v.coerceIn(0, 3600)) } }, "Cooldown (s)", Modifier.weight(1f))
                    }
                    Toggle("Check connection status in the background", s.statusCheckEnabled, { v -> up { it.copy(statusCheckEnabled = v) } })
                }
                Panel(Modifier.fillMaxWidth(), title = "About") {
                    KV(listOf("Product" to "SysAdmin Pro for Windows", "Version" to BuildConfig.VERSION_NAME, "Java runtime" to System.getProperty("java.version"),
                        "OS" to "${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})", "Data folder" to AppPaths.home.absolutePath), 120)
                }
            }
        }
    }
}
