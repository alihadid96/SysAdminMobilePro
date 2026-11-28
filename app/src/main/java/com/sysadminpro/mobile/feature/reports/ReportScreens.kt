package com.sysadminpro.mobile.feature.reports

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.db.ReportEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.util.AppFiles
import com.sysadminpro.mobile.feature.folders.ReportRow
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.Dropdown
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.ScrollColumn
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.SwitchRow
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class ReportsViewModel @Inject constructor(
    private val builder: ReportBuilder, private val db: AppDatabase, private val files: AppFiles, val settings: AppSettings,
) : ViewModel() {
    val reports = db.reports().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val folders = db.folders().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val connections = db.connections().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val busy = MutableStateFlow(false)
    val generated = MutableStateFlow<List<File>>(emptyList())
    val error = MutableStateFlow<String?>(null)

    fun generate(r: ReportRequest) = viewModelScope.launch {
        busy.value = true; error.value = null; generated.value = emptyList()
        try { generated.value = builder.generate(r) } catch (e: Exception) { error.value = e.message ?: e.javaClass.simpleName }
        busy.value = false
    }
    fun share(f: File) = files.share(f, AppFiles.mimeFor(f.name), "Share report")
    fun open(f: File) = files.open(f, AppFiles.mimeFor(f.name))
    fun delete(r: ReportEntity) = viewModelScope.launch { File(r.filePath).delete(); db.reports().delete(r.id) }

    fun saveLogo(ctx: Context, uri: Uri) = viewModelScope.launch {
        val out = File(files.brandingDir(), "logo.img")
        ctx.contentResolver.openInputStream(uri)?.use { i -> out.outputStream().use { i.copyTo(it) } }
        settings.update { it.copy(logoPath = out.absolutePath) }
    }
}

private val KINDS = listOf(ReportKind.FOLDER, ReportKind.SSH, ReportKind.RDP, ReportKind.PING, ReportKind.TRACEROUTE, ReportKind.MTR, ReportKind.PORTS,
    ReportKind.SECURITY, ReportKind.VULNS, ReportKind.INVENTORY, ReportKind.COMBINED)

private fun parseDate(s: String): Long? = try { if (s.isBlank()) null else SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s.trim())?.time } catch (_: Exception) { null }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReportGeneratorScreen(initialKind: String, folderId: Long, connId: Long, diagId: Long, assessmentId: Long, vm: ReportsViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val folders by vm.folders.collectAsStateWithLifecycle()
    val conns by vm.connections.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val generated by vm.generated.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val s by vm.settings.state.collectAsStateWithLifecycle()
    var kind by remember { mutableStateOf(initialKind.ifBlank { ReportKind.COMBINED }) }
    var folder by remember { mutableStateOf<FolderEntity?>(null) }
    var conn by remember { mutableStateOf<ConnectionEntity?>(null) }
    LaunchedEffect(folders, conns) {
        if (folder == null && folderId > 0) folder = folders.firstOrNull { it.id == folderId }
        if (conn == null && connId > 0) conn = conns.firstOrNull { it.id == connId }
    }
    var formats by remember { mutableStateOf(setOf(ReportFormat.PDF)) }
    var title by remember { mutableStateOf("") }
    var company by remember { mutableStateOf(s.companyName) }
    var author by remember { mutableStateOf(s.reportAuthor) }
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    var signature by remember { mutableStateOf(true) }
    val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) vm.saveLogo(ctx, uri) }

    val needsFolder = kind == ReportKind.FOLDER
    val needsConn = kind == ReportKind.SSH || kind == ReportKind.RDP
    val defaultTitle = when {
        needsFolder && folder != null -> "${folder!!.name} Infrastructure Report"
        needsConn && conn != null -> "${conn!!.name} ${kind} Report"
        else -> "$kind Report"
    }

    Column {
        AppTopBar("Generate report", onBack = { nav.popBackStack() })
        ScrollColumn {
            SectionCard("Report type") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dropdown("Type", KINDS, kind, { it }, { kind = it })
                    if (needsFolder || kind in listOf(ReportKind.VULNS, ReportKind.INVENTORY, ReportKind.PING, ReportKind.TRACEROUTE, ReportKind.MTR, ReportKind.PORTS, ReportKind.SECURITY))
                        Dropdown(if (needsFolder) "Folder" else "Folder (optional)", listOf<FolderEntity?>(null) + folders, folder, { it?.name ?: if (needsFolder) "Select…" else "All folders" }, { folder = it })
                    if (needsConn) {
                        val list = conns.filter { it.type in (if (kind == ReportKind.SSH) ConnType.SHELL else ConnType.DESKTOP) }
                        Dropdown("Connection", listOf<ConnectionEntity?>(null) + list, conn, { it?.let { c -> "${c.name} (${c.host})" } ?: "Select…" }, { conn = it })
                    }
                    if (diagId > 0) Text("Single diagnostic run #$diagId", style = MaterialTheme.typography.bodySmall)
                    if (assessmentId > 0) Text("Single assessment #$assessmentId", style = MaterialTheme.typography.bodySmall)
                }
            }
            SectionCard("Formats") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReportFormat.ALL.forEach { f -> FilterChip(f in formats, { formats = if (f in formats) formats - f else formats + f }, { Text(f) }) }
                }
            }
            SectionCard("Customization") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(title, { title = it }, "Report title", supporting = "Default: $defaultTitle")
                    Field(company, { company = it }, "Company name")
                    Field(author, { author = it }, "Report author")
                    Row {
                        Field(from, { from = it }, "From (yyyy-MM-dd)", Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Field(to, { to = it }, "To (yyyy-MM-dd)", Modifier.weight(1f))
                    }
                    Field(summary, { summary = it }, "Executive summary (blank = auto-generated)", singleLine = false, minLines = 3)
                    SwitchRow("Signature section", null, signature) { signature = it }
                    Row {
                        OutlinedButton(onClick = { logoPicker.launch("image/*") }) { Text(if (s.logoPath.isBlank()) "Add company logo" else "Change logo") }
                        if (s.logoPath.isNotBlank()) { Spacer(Modifier.width(8.dp)); OutlinedButton(onClick = { vm.settings.update { it.copy(logoPath = "") } }) { Text("Remove logo") } }
                    }
                }
            }
            ErrorText(error)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy && formats.isNotEmpty() && (!needsFolder || folder != null) && (!needsConn || conn != null), onClick = {
                vm.settings.update { it.copy(companyName = company, reportAuthor = author) }
                vm.generate(ReportRequest(kind = kind, formats = formats, title = title.ifBlank { defaultTitle }, folderId = folder?.id,
                    connectionId = conn?.id, diagnosticId = diagId.takeIf { it > 0 }, assessmentId = assessmentId.takeIf { it > 0 },
                    dateFrom = parseDate(from), dateTo = parseDate(to), executiveSummary = summary, includeSignature = signature, company = company, author = author))
            }) { Icon(Icons.AutoMirrored.Filled.Article, null); Spacer(Modifier.width(6.dp)); Text("Generate") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (generated.isNotEmpty()) SectionCard("Generated — saved in ${folder?.name ?: "global reports"}") {
                generated.forEach { f ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(f.name, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { vm.open(f) }) { Text("Open") }
                        Spacer(Modifier.width(6.dp))
                        Button(onClick = { vm.share(f) }) { Text("Share") }
                    }
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
fun ReportsListScreen(vm: ReportsViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val reports by vm.reports.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    Column {
        AppTopBar("Reports", "${reports.size} saved", onBack = { nav.popBackStack() })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Button(onClick = { nav.navigate(com.sysadminpro.mobile.ui.nav.Routes.report("")) }, modifier = Modifier.fillMaxWidth()) { Text("New report") } }
            if (reports.isEmpty()) item { EmptyState(Icons.AutoMirrored.Filled.Article, "No reports", "Generate PDF, Excel, CSV, JSON or HTML reports.") }
            items(reports, key = { it.id }) { r ->
                Column {
                    Text(folders.firstOrNull { it.id == r.folderId }?.name ?: "Global", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ReportRow(r, onOpen = { vm.open(File(r.filePath)) }, onShare = { vm.share(File(r.filePath)) }, onDelete = { vm.delete(r) })
                }
            }
        }
    }
}
