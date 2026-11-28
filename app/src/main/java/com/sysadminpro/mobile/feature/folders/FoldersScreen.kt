package com.sysadminpro.mobile.feature.folders

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.dashboard.ConnRow
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ConfirmDialog
import com.sysadminpro.mobile.ui.components.Dropdown
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.Pill
import com.sysadminpro.mobile.ui.components.TagRow
import com.sysadminpro.mobile.ui.nav.LocalLaunch
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import com.sysadminpro.mobile.ui.theme.Medium
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

val FOLDER_COLORS = listOf(0xFF22D3EE, 0xFFA3E635, 0xFFF97316, 0xFFE11D48, 0xFFA78BFA, 0xFFEAB308, 0xFF3B82F6, 0xFF14B8A6, 0xFFEC4899, 0xFF94A3B8)

data class FolderNode(val folder: FolderEntity, val depth: Int, val ssh: Int, val rdp: Int, val hasChildren: Boolean, val expanded: Boolean)

data class FoldersUi(val nodes: List<FolderNode> = emptyList(), val matches: List<ConnectionEntity> = emptyList(), val all: List<FolderEntity> = emptyList())

@HiltViewModel
class FoldersViewModel @Inject constructor(private val repo: FolderRepository) : ViewModel() {
    val query = MutableStateFlow("")
    val sort = MutableStateFlow("name")
    val favoritesOnly = MutableStateFlow(false)
    val expanded = MutableStateFlow(setOf<Long>())

    val ui = combine(repo.folders, repo.connections, combine(query, sort, favoritesOnly) { q, s, f -> Triple(q, s, f) }, expanded) { folders, conns, (q, s, fav), exp ->
        val counts = conns.groupBy { it.folderId }
        fun total(id: Long, type: String): Int = (counts[id]?.count { it.type == type } ?: 0) + folders.filter { it.parentId == id }.sumOf { total(it.id, type) }
        val comparator: Comparator<FolderEntity> = when (s) {
            "date" -> compareByDescending { it.createdAt }
            "type" -> compareByDescending<FolderEntity> { total(it.id, ConnType.SSH) }.thenByDescending { total(it.id, ConnType.RDP) }
            else -> compareBy { it.name.lowercase() }
        }
        val ql = q.trim().lowercase()
        val nodes = mutableListOf<FolderNode>()
        fun matchesFolder(f: FolderEntity) = f.name.lowercase().contains(ql) || f.tags.lowercase().contains(ql) || f.description.lowercase().contains(ql)
        if (ql.isNotEmpty() || fav) {
            folders.filter { (ql.isEmpty() || matchesFolder(it)) && (!fav || it.favorite) }.sortedWith(comparator).forEach {
                nodes += FolderNode(it, 0, total(it.id, ConnType.SSH), total(it.id, ConnType.RDP), false, false)
            }
        } else {
            fun walk(parent: Long?, depth: Int) {
                folders.filter { it.parentId == parent }.sortedWith(compareByDescending<FolderEntity> { it.favorite }.then(comparator)).forEach { f ->
                    val hasChildren = folders.any { it.parentId == f.id }
                    val isExp = f.id in exp
                    nodes += FolderNode(f, depth, total(f.id, ConnType.SSH), total(f.id, ConnType.RDP), hasChildren, isExp)
                    if (isExp) walk(f.id, depth + 1)
                }
            }
            walk(null, 0)
            // orphans (parent deleted) at root
            folders.filter { it.parentId != null && folders.none { p -> p.id == it.parentId } }.forEach { nodes += FolderNode(it, 0, 0, 0, false, false) }
        }
        val matches = if (ql.isEmpty()) emptyList() else conns.filter {
            it.name.lowercase().contains(ql) || it.host.lowercase().contains(ql) || it.tags.lowercase().contains(ql) || it.username.lowercase().contains(ql)
        }.let { list -> when (s) { "date" -> list.sortedByDescending { it.createdAt }; "type" -> list.sortedBy { it.type }; else -> list.sortedBy { it.name.lowercase() } } }
        FoldersUi(nodes, matches, folders)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FoldersUi())

    fun toggle(id: Long) { expanded.value = if (id in expanded.value) expanded.value - id else expanded.value + id }
    fun save(f: FolderEntity) = viewModelScope.launch { repo.save(f) }
    fun delete(id: Long) = viewModelScope.launch { repo.delete(id) }
    fun duplicate(id: Long) = viewModelScope.launch { repo.duplicate(id) }
    fun favorite(f: FolderEntity) = viewModelScope.launch { repo.toggleFavorite(f) }
    fun move(id: Long, parent: Long?) = viewModelScope.launch { repo.move(id, parent) }
}

@Composable
fun FoldersScreen(vm: FoldersViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val q by vm.query.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val fav by vm.favoritesOnly.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val launch = LocalLaunch.current
    var editing by remember { mutableStateOf<FolderEntity?>(null) }
    var deleting by remember { mutableStateOf<FolderEntity?>(null) }
    var moving by remember { mutableStateOf<FolderEntity?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    val wide = LocalConfiguration.current.screenWidthDp >= 840
    var selected by remember { mutableStateOf<Long?>(null) }

    Scaffold(
        topBar = {
            AppTopBar("Folders", "${ui.all.size} folders") {
                IconButton(onClick = { nav.navigate(Routes.backup()) }) { Icon(Icons.Filled.UploadFile, "Backup & restore") }
                Box {
                    IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        listOf("name" to "Name", "date" to "Date created", "type" to "Connection count").forEach { (k, l) ->
                            DropdownMenuItem(text = { Text(if (sort == k) "✓ $l" else l) }, onClick = { vm.sort.value = k; sortMenu = false })
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { editing = FolderEntity(name = "") }, icon = { Icon(Icons.Filled.CreateNewFolder, null) }, text = { Text("New folder") })
        },
    ) { pad ->
        Row(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.weight(1f)) {
                OutlinedTextField(q, { vm.query.value = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), placeholder = { Text("Search folders, servers, tags") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true)
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(fav, { vm.favoritesOnly.value = !fav }, { Text("Favorites") }, leadingIcon = { Icon(Icons.Filled.Star, null, Modifier.size(16.dp)) })
                }
                if (ui.nodes.isEmpty() && ui.matches.isEmpty()) {
                    EmptyState(Icons.Filled.Folder, if (q.isBlank()) "No folders yet" else "No results", "Create folders like Production or Development and organize SSH/RDP servers inside them.")
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ui.nodes, key = { it.folder.id }) { n ->
                        FolderCard(n, onOpen = { if (wide) selected = n.folder.id else nav.navigate(Routes.folder(n.folder.id)) }, onToggle = { vm.toggle(n.folder.id) },
                            onEdit = { editing = n.folder }, onDelete = { deleting = n.folder }, onDuplicate = { vm.duplicate(n.folder.id) },
                            onFavorite = { vm.favorite(n.folder) }, onMove = { moving = n.folder },
                            onSubfolder = { editing = FolderEntity(name = "", parentId = n.folder.id, color = n.folder.color) },
                            onExport = { nav.navigate(Routes.backup(n.folder.id)) })
                    }
                    if (ui.matches.isNotEmpty()) {
                        item { Text("Connections", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                        items(ui.matches, key = { "c" + it.id }) { c -> ConnRow(c) { launch(c) } }
                    }
                }
            }
            if (wide) {
                Box(Modifier.weight(1.4f).fillMaxSize()) {
                    val id = selected
                    if (id != null) FolderWorkspaceScreen(id, embedded = true)
                    else EmptyState(Icons.Filled.Folder, "Select a folder", "Its workspace opens here.")
                }
            }
        }
    }

    editing?.let { f -> FolderDialog(f, ui.all, onSave = { vm.save(it); editing = null }, onDismiss = { editing = null }) }
    deleting?.let { f ->
        ConfirmDialog("Delete '${f.name}'?", "This deletes the folder, its subfolders, all SSH/RDP profiles and diagnostics inside it. Export a backup first if needed.",
            "Delete", true, { vm.delete(f.id) }, { deleting = null })
    }
    moving?.let { f ->
        val options = listOf<FolderEntity?>(null) + ui.all.filter { it.id != f.id }
        var target by remember(f.id) { mutableStateOf<FolderEntity?>(ui.all.firstOrNull { it.id == f.parentId }) }
        AlertDialog(onDismissRequest = { moving = null }, title = { Text("Move '${f.name}'") },
            text = { Dropdown("Parent folder", options, target, { it?.name ?: "— Top level —" }, { target = it }) },
            confirmButton = { TextButton(onClick = { vm.move(f.id, target?.id); moving = null }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } })
    }
}

@Composable
private fun FolderCard(
    n: FolderNode, onOpen: () -> Unit, onToggle: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onDuplicate: () -> Unit,
    onFavorite: () -> Unit, onMove: () -> Unit, onSubfolder: () -> Unit, onExport: () -> Unit,
) {
    val f = n.folder
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(start = (n.depth * 18).dp).clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (n.hasChildren) IconButton(onClick = onToggle, modifier = Modifier.size(28.dp)) { Icon(if (n.expanded) Icons.Filled.ExpandMore else Icons.Filled.ChevronRight, null) }
            else Spacer(Modifier.width(28.dp))
            Box(Modifier.size(38.dp).background(Color(f.color).copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Folder, null, tint = Color(f.color))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    if (f.isDemo) { Spacer(Modifier.width(6.dp)); Pill("DEMO", MaterialTheme.colorScheme.error) }
                }
                if (f.description.isNotBlank()) Text(f.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("${n.ssh} SSH"); Pill("${n.rdp} RDP", MaterialTheme.colorScheme.tertiary)
                    Pill("Total ${n.ssh + n.rdp}", MaterialTheme.colorScheme.secondary)
                }
                if (f.tags.isNotBlank()) { Spacer(Modifier.height(4.dp)); TagRow(Fmt.tags(f.tags)) }
            }
            IconButton(onClick = onFavorite) { Icon(if (f.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite", tint = if (f.favorite) Medium else MaterialTheme.colorScheme.onSurfaceVariant) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Open workspace") }, onClick = { menu = false; onOpen() })
                    DropdownMenuItem(text = { Text("Edit / rename") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("New subfolder") }, onClick = { menu = false; onSubfolder() })
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text("Move…") }, onClick = { menu = false; onMove() })
                    DropdownMenuItem(text = { Text("Export backup") }, onClick = { menu = false; onExport() })
                    DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
fun FolderDialog(f: FolderEntity, all: List<FolderEntity>, onSave: (FolderEntity) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(f.name) }
    var desc by remember { mutableStateOf(f.description) }
    var tags by remember { mutableStateOf(f.tags) }
    var color by remember { mutableStateOf(f.color) }
    var parent by remember { mutableStateOf(all.firstOrNull { it.id == f.parentId }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (f.id == 0L) "New folder" else "Edit folder") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, "Name")
                Field(desc, { desc = it }, "Description", singleLine = false)
                Field(tags, { tags = it }, "Tags", supporting = "Comma separated, e.g. linux, prod, dmz")
                Dropdown("Parent folder", listOf<FolderEntity?>(null) + all.filter { it.id != f.id }, parent, { it?.name ?: "— Top level —" }, { parent = it })
                Text("Color", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FOLDER_COLORS.take(5).forEach { c -> ColorDot(c, c == color) { color = c } }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FOLDER_COLORS.drop(5).forEach { c -> ColorDot(c, c == color) { color = c } }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                onSave(f.copy(name = name.trim(), description = desc.trim(), tags = Fmt.tags(tags).joinToString(","), color = color, parentId = parent?.id))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ColorDot(c: Long, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(32.dp).background(Color(c), CircleShape)
        .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
        .clickable(onClick = onClick))
}

@Composable
fun AddConnectionFab(folderId: Long) {
    val nav = LocalNav.current
    var open by remember { mutableStateOf(false) }
    Box {
        ExtendedFloatingActionButton(onClick = { open = true }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add") })
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text("Add SSH server") }, leadingIcon = { Icon(Icons.Filled.Terminal, null) }, onClick = { open = false; nav.navigate(Routes.editConnection(folderId, ConnType.SSH)) })
            DropdownMenuItem(text = { Text("Add Mosh server") }, leadingIcon = { Icon(Icons.Filled.Terminal, null) }, onClick = { open = false; nav.navigate(Routes.editConnection(folderId, ConnType.MOSH)) })
            DropdownMenuItem(text = { Text("Add Telnet device") }, leadingIcon = { Icon(Icons.Filled.Terminal, null) }, onClick = { open = false; nav.navigate(Routes.editConnection(folderId, ConnType.TELNET)) })
            DropdownMenuItem(text = { Text("Add RDP server") }, leadingIcon = { Icon(Icons.Filled.Computer, null) }, onClick = { open = false; nav.navigate(Routes.editConnection(folderId, ConnType.RDP)) })
            DropdownMenuItem(text = { Text("Add VNC server") }, leadingIcon = { Icon(Icons.Filled.Computer, null) }, onClick = { open = false; nav.navigate(Routes.editConnection(folderId, ConnType.VNC)) })
        }
    }
}
