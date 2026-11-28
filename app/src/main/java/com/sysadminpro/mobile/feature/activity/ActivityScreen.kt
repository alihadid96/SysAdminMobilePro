package com.sysadminpro.mobile.feature.activity

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.ActivityEntity
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.Dropdown
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class ActivityViewModel @Inject constructor(db: AppDatabase) : ViewModel() {
    val all = db.activity().observeSince(System.currentTimeMillis() - 365L * 86_400_000).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val folders = db.folders().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

@Composable
fun ActivityScreen(folderId: Long, vm: ActivityViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val all by vm.all.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    var range by remember { mutableStateOf("7d") }
    var folder by remember { mutableStateOf<FolderEntity?>(null) }
    var folderInit by remember { mutableStateOf(false) }
    if (!folderInit && folders.isNotEmpty()) { folder = folders.firstOrNull { it.id == folderId }; folderInit = true }
    var connType by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    val since = when (range) { "24h" -> 86_400_000L; "7d" -> 7 * 86_400_000L; "30d" -> 30 * 86_400_000L; else -> Long.MAX_VALUE }
    val now = System.currentTimeMillis()
    val list = all.filter { a ->
        (since == Long.MAX_VALUE || now - a.timestamp <= since) && (folder == null || a.folderId == folder?.id) &&
            (connType.isEmpty() || a.connectionType == connType) && (type.isEmpty() || a.type == type) &&
            (status.isEmpty() || a.status == status) && (server.isBlank() || a.server.contains(server, true) || a.message.contains(server, true))
    }
    Column {
        AppTopBar("Activity log", "${list.size} events", onBack = { nav.popBackStack() })
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("24h", "7d", "30d", "all").forEach { r -> FilterChip(range == r, { range = r }, { Text(r) }) }
                Spacer(Modifier.width(8.dp))
                listOf("" to "All types", "SSH" to "SSH", "RDP" to "RDP").forEach { (k, l) -> FilterChip(connType == k, { connType = k }, { Text(l) }) }
                Spacer(Modifier.width(8.dp))
                listOf("" to "Any status", "SUCCESS" to "Success", "FAILURE" to "Failure").forEach { (k, l) -> FilterChip(status == k, { status = k }, { Text(l) }) }
            }
            Row {
                Dropdown("Folder", listOf<FolderEntity?>(null) + folders, folder, { it?.name ?: "All folders" }, { folder = it }, Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Dropdown("Activity", listOf("") + ActivityType.ALL, type, { if (it.isEmpty()) "All" else it.replace('_', ' ').lowercase() }, { type = it }, Modifier.weight(1f))
            }
            OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp), placeholder = { Text("Filter by server") }, singleLine = true)
        }
        if (list.isEmpty()) EmptyState(Icons.Filled.History, "No matching activity", "Adjust the filters.")
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 40.dp)) {
            items(list, key = { it.id }) { a -> ActivityRow(a); HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
        }
    }
}

@Composable
fun ActivityRow(a: ActivityEntity) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Icon(when (a.status) { "FAILURE" -> Icons.Filled.Error; "SUCCESS" -> Icons.Filled.CheckCircle; else -> Icons.Filled.Info }, null, Modifier.size(18.dp),
            tint = if (a.status == "FAILURE") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(a.message, style = MaterialTheme.typography.bodySmall)
            Text("${Fmt.dateTimeSec(a.timestamp)} · ${a.type.replace('_', ' ').lowercase()}${if (a.server.isNotBlank()) " · ${a.server}" else ""}",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
