package com.sysadminpro.mobile.feature.folders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.ActivityEntity
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AssessmentEntity
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.DiagnosticEntity
import com.sysadminpro.mobile.core.db.FindingEntity
import com.sysadminpro.mobile.core.db.FindingStatus
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.db.NoteEntity
import com.sysadminpro.mobile.core.db.ReportEntity
import com.sysadminpro.mobile.core.db.TerminalLogEntity
import com.sysadminpro.mobile.core.util.AppFiles
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.ui.components.ConfirmDialog
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.KeyValue
import com.sysadminpro.mobile.ui.components.Pill
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.SeverityChip
import com.sysadminpro.mobile.ui.components.StatusDot
import com.sysadminpro.mobile.ui.components.TagRow
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.Dropdown
import com.sysadminpro.mobile.ui.nav.LocalLaunch
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import com.sysadminpro.mobile.ui.theme.Medium
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class Workspace(
    val folder: FolderEntity? = null, val subfolders: List<FolderEntity> = emptyList(), val connections: List<ConnectionEntity> = emptyList(),
    val diagnostics: List<DiagnosticEntity> = emptyList(), val assessments: List<AssessmentEntity> = emptyList(), val findings: List<FindingEntity> = emptyList(),
    val reports: List<ReportEntity> = emptyList(), val notes: List<NoteEntity> = emptyList(), val logs: List<TerminalLogEntity> = emptyList(),
    val activity: List<ActivityEntity> = emptyList(), val allFolders: List<FolderEntity> = emptyList(),
)

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val db: AppDatabase, private val repo: FolderRepository, private val ssh: SshManager, private val files: AppFiles,
) : ViewModel() {
    private val folderId = MutableStateFlow(0L)
    fun bind(id: Long) { folderId.value = id }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val ws: StateFlow<Workspace> = folderId.flatMapLatest { id ->
        val a: Flow<Workspace> = combine(db.folders().observe(id), db.folders().observeAll(), db.connections().observeByFolder(id), db.diagnostics().observeByFolder(id), db.assessments().observeByFolder(id)) { f, all, c, d, s ->
            Workspace(f, all.filter { it.parentId == id }, c, d, s, allFolders = all)
        }
        combine(a, db.findings().observeByFolder(id), db.reports().observeByFolder(id), db.notes().observeByFolder(id),
            combine(db.terminalLogs().observeByFolder(id), db.activity().observeByFolder(id)) { l, ac -> l to ac }) { w, fi, r, n, la ->
            w.copy(findings = fi, reports = r, notes = n, logs = la.first, activity = la.second)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Workspace())

    fun deleteConnection(c: ConnectionEntity) = viewModelScope.launch { repo.deleteConnection(c) }
    fun duplicate(c: ConnectionEntity) = viewModelScope.launch { repo.duplicateConnection(c) }
    fun move(c: ConnectionEntity, to: Long) = viewModelScope.launch { repo.moveConnection(c, to) }
    fun favorite(c: ConnectionEntity) = viewModelScope.launch { repo.toggleFavorite(c) }
    fun saveNote(n: NoteEntity) = viewModelScope.launch { repo.saveNote(n) }
    fun deleteNote(id: Long) = viewModelScope.launch { repo.deleteNote(id) }
    fun shareLog(l: TerminalLogEntity) = viewModelScope.launch {
        val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ssh.exportLog(l) }
        files.share(f, "text/plain", "Export terminal log")
    }
    fun deleteLog(l: TerminalLogEntity) = viewModelScope.launch { File(l.filePath).delete(); db.terminalLogs().delete(l.id) }
    fun shareReport(r: ReportEntity) { val f = File(r.filePath); if (f.exists()) files.share(f, AppFiles.mimeFor(f.name)) }
    fun openReport(r: ReportEntity) { val f = File(r.filePath); if (f.exists()) files.open(f, AppFiles.mimeFor(f.name)) }
    fun deleteReport(r: ReportEntity) = viewModelScope.launch { File(r.filePath).delete(); db.reports().delete(r.id) }
}

private val TABS = listOf("Overview", "SSH / Shell", "RDP / VNC", "Network", "Security", "Reports", "Activity")

@Composable
fun FolderWorkspaceScreen(folderId: Long, embedded: Boolean = false, vm: WorkspaceViewModel = hiltViewModel(key = "ws$folderId")) {
    vm.bind(folderId)
    val w by vm.ws.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val f = w.folder
    Scaffold(
        topBar = {
            AppTopBar(f?.name ?: "Folder", "${w.connections.count { it.type in ConnType.SHELL }} shell · ${w.connections.count { it.type in ConnType.DESKTOP }} desktop",
                onBack = if (embedded) null else { { nav.popBackStack(); Unit } }) {
                IconButton(onClick = { nav.navigate(Routes.report(com.sysadminpro.mobile.feature.reports.ReportKind.FOLDER, folderId)) }) { Icon(Icons.AutoMirrored.Filled.Article, "Folder report") }
                IconButton(onClick = { nav.navigate(Routes.backup(folderId)) }) { Icon(Icons.Filled.Download, "Export folder") }
            }
        },
        floatingActionButton = { if (tab in 0..2) AddConnectionFab(folderId) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 12.dp, containerColor = MaterialTheme.colorScheme.background) {
                TABS.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
            }
            when (tab) {
                0 -> OverviewTab(w, vm)
                1 -> ConnectionsTab(w, ConnType.SSH, vm)
                2 -> ConnectionsTab(w, ConnType.RDP, vm)
                3 -> NetworkTab(w, folderId)
                4 -> SecurityTab(w, folderId)
                5 -> ReportsTab(w, vm, folderId)
                6 -> ActivityTab(w)
            }
        }
    }
}

@Composable
private fun OverviewTab(w: Workspace, vm: WorkspaceViewModel) {
    val nav = LocalNav.current
    var editNote by remember { mutableStateOf<NoteEntity?>(null) }
    val f = w.folder ?: return
    LazyColumn(contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).background(Color(f.color).copy(alpha = 0.18f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Folder, null, tint = Color(f.color))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.titleLarge)
                        if (f.description.isNotBlank()) Text(f.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (f.favorite) Icon(Icons.Filled.Star, null, tint = Medium)
                }
                Spacer(Modifier.height(8.dp))
                TagRow(Fmt.tags(f.tags))
                Spacer(Modifier.height(8.dp))
                KeyValue("SSH connections", w.connections.count { it.type == ConnType.SSH }.toString())
                KeyValue("RDP connections", w.connections.count { it.type == ConnType.RDP }.toString())
                KeyValue("Total", w.connections.size.toString())
                KeyValue("Online", w.connections.count { it.lastStatus == "ONLINE" }.toString())
                KeyValue("Diagnostics", w.diagnostics.size.toString())
                KeyValue("Open findings", w.findings.count { it.status != FindingStatus.RESOLVED }.toString())
                KeyValue("Created", Fmt.dateTime(f.createdAt))
            }
        }
        if (w.subfolders.isNotEmpty()) item {
            SectionCard("Subfolders") {
                w.subfolders.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { nav.navigate(Routes.folder(s.id)) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = Color(s.color)); Spacer(Modifier.width(10.dp)); Text(s.name)
                    }
                }
            }
        }
        item {
            SectionCard("Notes", action = { IconButton(onClick = { editNote = NoteEntity(folderId = f.id, title = "", body = "") }) { Icon(Icons.AutoMirrored.Filled.NoteAdd, "Add note") } }) {
                if (w.notes.isEmpty()) Text("Runbooks, maintenance windows, contacts…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                w.notes.forEach { n ->
                    Column(Modifier.fillMaxWidth().clickable { editNote = n }.padding(vertical = 6.dp)) {
                        Text(n.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.bodyLarge)
                        Text(n.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        item {
            SectionCard("Saved terminal logs") {
                if (w.logs.isEmpty()) Text("SSH session output is saved here (encrypted) when sessions end.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                w.logs.forEach { l ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(l.connectionName, style = MaterialTheme.typography.bodyMedium)
                            Text("${Fmt.dateTime(l.startedAt)} · ${Fmt.bytes(l.sizeBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { vm.shareLog(l) }) { Icon(Icons.Filled.Share, "Export") }
                        IconButton(onClick = { vm.deleteLog(l) }) { Icon(Icons.Filled.Delete, "Delete") }
                    }
                }
            }
        }
    }
    editNote?.let { n ->
        var title by remember(n.id) { mutableStateOf(n.title) }
        var body by remember(n.id) { mutableStateOf(n.body) }
        AlertDialog(onDismissRequest = { editNote = null }, title = { Text(if (n.id == 0L) "New note" else "Edit note") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Field(title, { title = it }, "Title"); Field(body, { body = it }, "Note", singleLine = false, minLines = 5) } },
            confirmButton = { TextButton(onClick = { vm.saveNote(n.copy(title = title, body = body)); editNote = null }) { Text("Save") } },
            dismissButton = {
                Row {
                    if (n.id != 0L) TextButton(onClick = { vm.deleteNote(n.id); editNote = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { editNote = null }) { Text("Cancel") }
                }
            })
    }
}

@Composable
private fun ConnectionsTab(w: Workspace, type: String, vm: WorkspaceViewModel) {
    val group = if (type == ConnType.SSH) ConnType.SHELL else ConnType.DESKTOP
    val list = w.connections.filter { it.type in group }
    var deleting by remember { mutableStateOf<ConnectionEntity?>(null) }
    var moving by remember { mutableStateOf<ConnectionEntity?>(null) }
    if (list.isEmpty()) {
        EmptyState(if (type == ConnType.SSH) Icons.Filled.Terminal else Icons.Filled.Computer, if (type == ConnType.SSH) "No SSH, Mosh or Telnet connections" else "No RDP or VNC connections",
            "Tap Add to save a server in this folder.")
        return
    }
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list.sortedWith(compareByDescending<ConnectionEntity> { it.favorite }.thenBy { it.name.lowercase() }), key = { it.id }) { c ->
            ConnectionCard(c, onDelete = { deleting = c }, onMove = { moving = c }, vm = vm)
        }
    }
    deleting?.let { c -> ConfirmDialog("Delete '${c.name}'?", "The profile is removed. Vault credentials are kept.", "Delete", true, { vm.deleteConnection(c) }, { deleting = null }) }
    moving?.let { c ->
        var target by remember(c.id) { mutableStateOf(w.allFolders.firstOrNull { it.id == c.folderId }) }
        AlertDialog(onDismissRequest = { moving = null }, title = { Text("Move '${c.name}'") },
            text = { Dropdown("Destination folder", w.allFolders, target, { it?.name ?: "" }, { target = it }) },
            confirmButton = { TextButton(onClick = { target?.let { vm.move(c, it.id) }; moving = null }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } })
    }
}

@Composable
private fun ConnectionCard(c: ConnectionEntity, onDelete: () -> Unit, onMove: () -> Unit, vm: WorkspaceViewModel) {
    val nav = LocalNav.current
    val launch = LocalLaunch.current
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { launch(c) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (c.type in ConnType.SHELL) Icons.Filled.Terminal else Icons.Filled.Computer, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(c.lastStatus); Spacer(Modifier.width(6.dp))
                    Text(c.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    if (c.favorite) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Star, null, Modifier.size(14.dp), tint = Medium) }
                    if (c.isDemo) { Spacer(Modifier.width(6.dp)); Pill("DEMO", MaterialTheme.colorScheme.error) }
                    Spacer(Modifier.width(6.dp)); Pill(ConnType.label(c.type).uppercase(), if (c.type == ConnType.TELNET) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
                Text("${if (c.username.isNotBlank()) c.username + "@" else ""}${c.host}:${c.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(listOfNotNull(c.os.takeIf { it.isNotBlank() }, c.environment.takeIf { it.isNotBlank() }, "last ${Fmt.ago(c.lastConnectedAt)}").joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TagRow(Fmt.tags(c.tags))
            }
            IconButton(onClick = { launch(c) }) { Icon(Icons.Filled.PlayArrow, "Connect", tint = MaterialTheme.colorScheme.secondary) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; nav.navigate(Routes.editConnection(c.folderId, c.type, c.id)) })
                    DropdownMenuItem(text = { Text(if (c.favorite) "Unfavorite" else "Favorite") }, onClick = { menu = false; vm.favorite(c) })
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; vm.duplicate(c) })
                    DropdownMenuItem(text = { Text("Move to folder…") }, onClick = { menu = false; onMove() })
                    if (c.type == ConnType.SSH || c.type == ConnType.MOSH) {
                        DropdownMenuItem(text = { Text("Files (SFTP)") }, onClick = { menu = false; nav.navigate("files/${c.id}") })
                        DropdownMenuItem(text = { Text("Port forwarding / tunnels") }, onClick = { menu = false; nav.navigate("tunnels/${c.id}") })
                    }
                    DropdownMenuItem(text = { Text("Port test") }, onClick = { menu = false; nav.navigate(Routes.tool("tool/ports", c.host, c.folderId, c.id)) })
                    DropdownMenuItem(text = { Text("Ping") }, onClick = { menu = false; nav.navigate(Routes.tool("tool/ping", c.host, c.folderId, c.id)) })
                    DropdownMenuItem(text = { Text("Traceroute") }, onClick = { menu = false; nav.navigate(Routes.tool("tool/traceroute", c.host, c.folderId, c.id)) })
                    DropdownMenuItem(text = { Text("Security assessment") }, onClick = { menu = false; nav.navigate(Routes.runAssessment(c.id, c.host, c.folderId)) })
                    DropdownMenuItem(text = { Text("Generate report") }, onClick = { menu = false; nav.navigate(Routes.report(if (c.type in ConnType.SHELL) "SSH connection" else "RDP connection", c.folderId, c.id)) })
                    DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun NetworkTab(w: Workspace, folderId: Long) {
    val nav = LocalNav.current
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { nav.navigate(Routes.tool("tool/ping", folderId = folderId)) }) { Text("Ping") }
                OutlinedButton(onClick = { nav.navigate(Routes.tool("tool/traceroute", folderId = folderId)) }) { Text("Traceroute") }
                OutlinedButton(onClick = { nav.navigate(Routes.tool("tool/mtr", folderId = folderId)) }) { Text("MTR") }
            }
        }
        if (w.diagnostics.isEmpty()) item { EmptyState(Icons.Filled.NetworkPing, "No diagnostics yet", "Results of diagnostics started from this folder are stored here.") }
        items(w.diagnostics, key = { it.id }) { d -> DiagnosticRow(d) { nav.navigate("diag/${d.id}") } }
    }
}

@Composable
fun DiagnosticRow(d: DiagnosticEntity, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(d.tool, if (d.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp)); Text(d.target, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(Fmt.dateTime(d.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
            Text(d.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SecurityTab(w: Workspace, folderId: Long) {
    val nav = LocalNav.current
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { nav.navigate(Routes.runAssessment(folderId = folderId)) }) { Icon(Icons.Filled.Security, null); Spacer(Modifier.width(6.dp)); Text("Run assessment") }
                OutlinedButton(onClick = { nav.navigate(Routes.findings(folderId)) }) { Text("Findings") }
            }
        }
        if (w.assessments.isEmpty()) item { EmptyState(Icons.Filled.Security, "No assessments", "Assessment history for servers in this folder appears here.") }
        items(w.assessments, key = { "a" + it.id }) { a ->
            Card(Modifier.fillMaxWidth().clickable { nav.navigate("sec/assessment/${a.id}") }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(a.type, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text("${a.score}/100", style = MaterialTheme.typography.titleMedium, color = if (a.score >= 80) MaterialTheme.colorScheme.secondary else if (a.score >= 50) Medium else MaterialTheme.colorScheme.error)
                    }
                    Text("${a.target} · ${Fmt.dateTime(a.createdAt)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(a.summary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val open = w.findings.filter { it.status != FindingStatus.RESOLVED }
        if (open.isNotEmpty()) item { Text("Open findings", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
        items(open.take(30), key = { "f" + it.id }) { fi ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                SeverityChip(fi.severity); Spacer(Modifier.width(8.dp))
                Text(fi.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ReportsTab(w: Workspace, vm: WorkspaceViewModel, folderId: Long) {
    val nav = LocalNav.current
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { OutlinedButton(onClick = { nav.navigate(Routes.report("Folder infrastructure", folderId)) }) { Icon(Icons.AutoMirrored.Filled.Article, null); Spacer(Modifier.width(6.dp)); Text("Generate folder report") } }
        if (w.reports.isEmpty()) item { EmptyState(Icons.AutoMirrored.Filled.Article, "No reports", "Reports generated for this folder are saved here.") }
        items(w.reports, key = { it.id }) { r -> ReportRow(r, onOpen = { vm.openReport(r) }, onShare = { vm.shareReport(r) }, onDelete = { vm.deleteReport(r) }) }
    }
}

@Composable
fun ReportRow(r: ReportEntity, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(r.format)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${r.kind} · ${Fmt.dateTime(r.createdAt)} · ${Fmt.bytes(r.sizeBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onShare) { Icon(Icons.Filled.Share, "Share") }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "Delete") }
        }
    }
}

@Composable
private fun ActivityTab(w: Workspace) {
    if (w.activity.isEmpty()) { EmptyState(Icons.Filled.History, "No activity", "Connections, diagnostics and changes in this folder are logged here."); return }
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp)) {
        items(w.activity, key = { it.id }) { a -> com.sysadminpro.mobile.feature.activity.ActivityRow(a) }
    }
}
