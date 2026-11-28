package com.sysadminpro.mobile.ui.nav

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.feature.activity.ActivityScreen
import com.sysadminpro.mobile.feature.backup.BackupScreen
import com.sysadminpro.mobile.feature.dashboard.DashboardScreen
import com.sysadminpro.mobile.feature.folders.ConnectionEditScreen
import com.sysadminpro.mobile.feature.folders.FolderWorkspaceScreen
import com.sysadminpro.mobile.feature.folders.FoldersScreen
import com.sysadminpro.mobile.feature.launcher.LauncherViewModel
import com.sysadminpro.mobile.feature.network.DiagnosticDetailScreen
import com.sysadminpro.mobile.feature.network.DnsScreen
import com.sysadminpro.mobile.feature.network.MiscToolScreen
import com.sysadminpro.mobile.feature.network.MtrScreen
import com.sysadminpro.mobile.feature.network.PingScreen
import com.sysadminpro.mobile.feature.network.ToolsScreen
import com.sysadminpro.mobile.feature.network.TracerouteScreen
import com.sysadminpro.mobile.feature.rdp.RdpScreen
import com.sysadminpro.mobile.feature.vnc.VncScreen
import com.sysadminpro.mobile.feature.files.FileManagerScreen
import com.sysadminpro.mobile.feature.tunnels.TunnelsScreen
import com.sysadminpro.mobile.feature.network.PortTestScreen
import com.sysadminpro.mobile.feature.connections.ConnectionManagerScreen
import com.sysadminpro.mobile.feature.reports.ReportGeneratorScreen
import com.sysadminpro.mobile.feature.reports.ReportsListScreen
import com.sysadminpro.mobile.feature.security.AssessmentDetailScreen
import com.sysadminpro.mobile.feature.security.AssetsScreen
import com.sysadminpro.mobile.feature.security.FindingsScreen
import com.sysadminpro.mobile.feature.security.PortAuditScreen
import com.sysadminpro.mobile.feature.security.RunAssessmentScreen
import com.sysadminpro.mobile.feature.security.SecurityScreen
import com.sysadminpro.mobile.feature.settings.KnownHostsScreen
import com.sysadminpro.mobile.feature.settings.SettingsScreen
import com.sysadminpro.mobile.feature.settings.VaultScreen
import com.sysadminpro.mobile.feature.ssh.HostKeyPrompter
import com.sysadminpro.mobile.feature.terminal.TerminalScreen
import com.sysadminpro.mobile.ui.components.PasswordPrompt

val LocalNav = staticCompositionLocalOf<NavHostController> { error("no nav") }
val LocalLaunch = staticCompositionLocalOf<(ConnectionEntity) -> Unit> { {} }

private data class Tab(val route: String, val label: String, val icon: ImageVector)
private val tabs = listOf(
    Tab("home", "Home", Icons.Filled.Home), Tab("folders", "Folders", Icons.Filled.Folder),
    Tab("tools", "Tools", Icons.Filled.Construction), Tab("security", "Security", Icons.Filled.Security),
    Tab("settings", "Settings", Icons.Filled.Settings),
)

@Composable
fun AppRoot() {
    val nav = rememberNavController()
    val launcher: LauncherViewModel = hiltViewModel()
    val pw by launcher.passwordFor.collectAsStateWithLifecycle()
    val err by launcher.error.collectAsStateWithLifecycle()
    val hostKey by HostKeyPrompter.request.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { launcher.navigate.collect { nav.navigate(it) } }

    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val showBar = tabs.any { it.route == current }
    val wide = LocalConfiguration.current.screenWidthDp >= 600

    fun go(route: String) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true; restoreState = true
    }

    CompositionLocalProvider(LocalNav provides nav, LocalLaunch provides { c -> launcher.launch(c) }) {
        Row(Modifier.fillMaxSize()) {
            if (wide && showBar) NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Spacer(Modifier.height(24.dp))
                tabs.forEach { t -> NavigationRailItem(selected = current == t.route, onClick = { go(t.route) }, icon = { Icon(t.icon, null) }, label = { Text(t.label) }) }
            }
            Scaffold(
                modifier = Modifier.weight(1f),
                bottomBar = {
                    if (!wide && showBar) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        tabs.forEach { t -> NavigationBarItem(selected = current == t.route, onClick = { go(t.route) }, icon = { Icon(t.icon, null) }, label = { Text(t.label) }) }
                    }
                },
            ) { inner ->
                NavHost(nav, startDestination = "home", modifier = Modifier.padding(inner)) {
                    composable("home") { DashboardScreen() }
                    composable("folders") { FoldersScreen() }
                    composable("tools") { ToolsScreen() }
                    composable("security") { SecurityScreen() }
                    composable("settings") { SettingsScreen() }
                    composable("folder/{id}", listOf(navArgument("id") { type = NavType.LongType })) { FolderWorkspaceScreen(it.arguments!!.getLong("id")) }
                    composable("conn_edit?folderId={folderId}&type={type}&id={id}", listOf(
                        navArgument("folderId") { type = NavType.LongType; defaultValue = 0L },
                        navArgument("type") { type = NavType.StringType; defaultValue = "SSH" },
                        navArgument("id") { type = NavType.LongType; defaultValue = 0L },
                    )) { ConnectionEditScreen(it.arguments!!.getLong("folderId"), it.arguments!!.getString("type") ?: "SSH", it.arguments!!.getLong("id")) }
                    composable("terminal?sessionId={sessionId}", listOf(navArgument("sessionId") { type = NavType.StringType; nullable = true; defaultValue = null })) {
                        TerminalScreen(it.arguments?.getString("sessionId"))
                    }
                    composable("rdp/{sessionId}") { RdpScreen(it.arguments?.getString("sessionId") ?: "") }
                    composable("vnc/{sessionId}") { VncScreen(it.arguments?.getString("sessionId") ?: "") }
                    composable("files/{connId}", listOf(navArgument("connId") { type = NavType.LongType })) { FileManagerScreen(it.arguments!!.getLong("connId")) }
                    composable("tunnels/{connId}", listOf(navArgument("connId") { type = NavType.LongType })) { TunnelsScreen(it.arguments!!.getLong("connId")) }
                    composable("connections") { ConnectionManagerScreen() }
                    toolRoute("tool/ports") { t, f, c -> PortTestScreen(t, f, c) }
                    toolRoute("tool/ping") { t, f, c -> PingScreen(t, f, c) }
                    toolRoute("tool/traceroute") { t, f, c -> TracerouteScreen(t, f, c) }
                    toolRoute("tool/mtr") { t, f, c -> MtrScreen(t, f, c) }
                    toolRoute("tool/dns") { t, f, _ -> DnsScreen(t, f) }
                    composable("tool/misc/{kind}?target={target}", listOf(navArgument("target") { type = NavType.StringType; defaultValue = "" })) {
                        MiscToolScreen(it.arguments?.getString("kind") ?: "port", it.arguments?.getString("target") ?: "")
                    }
                    composable("diag/{id}", listOf(navArgument("id") { type = NavType.LongType })) { DiagnosticDetailScreen(it.arguments!!.getLong("id")) }
                    composable("sec/assets") { AssetsScreen() }
                    composable("sec/findings?folderId={folderId}", listOf(navArgument("folderId") { type = NavType.LongType; defaultValue = 0L })) {
                        FindingsScreen(it.arguments!!.getLong("folderId").takeIf { id -> id > 0 })
                    }
                    composable("sec/run?connId={connId}&target={target}&folderId={folderId}", listOf(
                        navArgument("connId") { type = NavType.LongType; defaultValue = 0L },
                        navArgument("target") { type = NavType.StringType; defaultValue = "" },
                        navArgument("folderId") { type = NavType.LongType; defaultValue = 0L },
                    )) { RunAssessmentScreen(it.arguments!!.getLong("connId"), it.arguments!!.getString("target") ?: "", it.arguments!!.getLong("folderId")) }
                    composable("sec/ports/{assetId}", listOf(navArgument("assetId") { type = NavType.LongType })) { PortAuditScreen(it.arguments!!.getLong("assetId")) }
                    composable("sec/assessment/{id}", listOf(navArgument("id") { type = NavType.LongType })) { AssessmentDetailScreen(it.arguments!!.getLong("id")) }
                    composable("reports/new?kind={kind}&folderId={folderId}&connId={connId}&diagId={diagId}&assessmentId={assessmentId}", listOf(
                        navArgument("kind") { type = NavType.StringType; defaultValue = "" },
                        navArgument("folderId") { type = NavType.LongType; defaultValue = 0L },
                        navArgument("connId") { type = NavType.LongType; defaultValue = 0L },
                        navArgument("diagId") { type = NavType.LongType; defaultValue = 0L },
                        navArgument("assessmentId") { type = NavType.LongType; defaultValue = 0L },
                    )) { e ->
                        val a = e.arguments!!
                        ReportGeneratorScreen(a.getString("kind") ?: "", a.getLong("folderId"), a.getLong("connId"), a.getLong("diagId"), a.getLong("assessmentId"))
                    }
                    composable("reports") { ReportsListScreen() }
                    composable("vault") { VaultScreen() }
                    composable("knownhosts") { KnownHostsScreen() }
                    composable("backup?folderId={folderId}", listOf(navArgument("folderId") { type = NavType.LongType; defaultValue = 0L })) {
                        BackupScreen(it.arguments!!.getLong("folderId"))
                    }
                    composable("activity?folderId={folderId}", listOf(navArgument("folderId") { type = NavType.LongType; defaultValue = 0L })) {
                        ActivityScreen(it.arguments!!.getLong("folderId"))
                    }
                }
            }
        }
    }

    pw?.let { c ->
        PasswordPrompt("Connect to ${c.name}", "${c.username}@${c.host}:${c.port}\nThe password is used for this session only and is not stored.",
            onSubmit = { p -> launcher.passwordFor.value = null; launcher.launch(c, p) }, onDismiss = { launcher.passwordFor.value = null })
    }
    err?.let { e ->
        AlertDialog(onDismissRequest = { launcher.error.value = null }, title = { Text("Connection") }, text = { Text(e) },
            confirmButton = { TextButton(onClick = { launcher.error.value = null }) { Text("OK") } })
    }
    hostKey?.let { req ->
        val changed = req.previousFingerprint != null
        AlertDialog(
            onDismissRequest = {},
            icon = { if (changed) Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(if (changed) "HOST KEY CHANGED" else "Verify host key") },
            text = {
                Column {
                    if (changed) Text("The host key for ${req.host}:${req.port} differs from the saved key. This may indicate a man-in-the-middle attack or a reinstalled server.",
                        color = MaterialTheme.colorScheme.error)
                    else Text("First connection to ${req.host}:${req.port}. Confirm the fingerprint with the server administrator before trusting it.")
                    Spacer(Modifier.height(8.dp))
                    Text(req.keyType, style = MaterialTheme.typography.labelMedium)
                    Text(req.fingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    if (changed) { Spacer(Modifier.height(6.dp)); Text("Previous: ${req.previousFingerprint}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { req.result.complete(true) }) { Text(if (changed) "Replace & connect" else "Trust & connect", color = if (changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) } },
            dismissButton = { TextButton(onClick = { req.result.complete(false) }) { Text("Reject") } },
        )
    }
}

private fun androidx.navigation.NavGraphBuilder.toolRoute(base: String, content: @Composable (String, Long, Long) -> Unit) {
    composable("$base?target={target}&folderId={folderId}&connId={connId}", listOf(
        navArgument("target") { type = NavType.StringType; defaultValue = "" },
        navArgument("folderId") { type = NavType.LongType; defaultValue = 0L },
        navArgument("connId") { type = NavType.LongType; defaultValue = 0L },
    )) { content(it.arguments?.getString("target") ?: "", it.arguments?.getLong("folderId") ?: 0L, it.arguments?.getLong("connId") ?: 0L) }
}
