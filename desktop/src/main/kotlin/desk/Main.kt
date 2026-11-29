package desk

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import com.sun.jna.Library
import com.sun.jna.Native
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.net.Alerts
import com.sysadminpro.mobile.core.security.DeviceAuth
import com.sysadminpro.mobile.core.util.AppPaths
import com.sysadminpro.mobile.feature.reports.ReportFormat
import com.sysadminpro.mobile.feature.reports.ReportKind
import com.sysadminpro.mobile.feature.reports.ReportRequest
import com.sysadminpro.mobile.feature.network.NetTools
import com.sysadminpro.mobile.feature.network.PingEvent
import com.sysadminpro.mobile.feature.session.SessionService
import desk.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import java.awt.SystemTray
import java.awt.TrayIcon
import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess

private interface K32 : Library { fun SetThreadExecutionState(flags: Int): Int }

/** Keeps Windows from sleeping while sessions or transfers are active (Settings → keep the PC awake). */
private fun startKeepAwake() {
    if (!AppPaths.isWindows) return
    val k = try { Native.load("kernel32", K32::class.java) } catch (_: Throwable) { return }
    Thread({
        while (true) {
            try {
                val busy = SessionService.activeCount() > 0 || Graph.transfers.runningCount() > 0
                if (busy && Graph.settings.value.keepScreenOn) k.SetThreadExecutionState(0x00000001) // ES_SYSTEM_REQUIRED: reset the idle timer
                Thread.sleep(30_000)
            } catch (_: InterruptedException) { return@Thread } catch (_: Throwable) {}
        }
    }, "keep-awake").apply { isDaemon = true }.start()
}

private fun installTray(onOpen: () -> Unit, onQuit: () -> Unit) {
    if (!SystemTray.isSupported()) return
    try {
        val img = ImageIO.read(Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")) ?: return
        val menu = java.awt.PopupMenu()
        menu.add(java.awt.MenuItem("Open SysAdmin Pro").apply { addActionListener { onOpen() } })
        menu.add(java.awt.MenuItem("Quit").apply { addActionListener { onQuit() } })
        val icon = TrayIcon(img, "SysAdmin Pro", menu).apply { isImageAutoSize = true; addActionListener { onOpen() } }
        SystemTray.getSystemTray().add(icon)
        Alerts.tray = icon
    } catch (_: Throwable) {}
}

fun main(args: Array<String>) {
    val smokeIdx = args.indexOf("--smoke")
    val smokeFile = if (smokeIdx >= 0) args.getOrNull(smokeIdx + 1)?.let { File(it) } else null
    if (smokeFile != null) {
        System.setProperty("sysadminpro.smoke", "1")
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { smokeFile.appendText("FAIL uncaught on ${t.name}: ${e.stackTraceToString().take(4000)}\n") } catch (_: Exception) {}
            exitProcess(2)
        }
    }
    Graph.init()
    AuthBroker.install()
    CoroutineScope(Dispatchers.IO).launch { AuthBroker.helloAvailable = runCatching { DeviceAuth.helloAvailable() }.getOrDefault(false) }
    startKeepAwake()
    Runtime.getRuntime().addShutdownHook(Thread { runCatching { Graph.db.flush() } })

    application {
        val state = rememberWindowState(size = DpSize(1360.dp, 860.dp), position = WindowPosition(Alignment.Center))
        var confirmExit by remember { mutableStateOf(false) }
        fun quit() { runCatching { Graph.db.flush() }; exitApplication() }
        LaunchedEffect(Unit) { if (smokeFile == null) installTray(onOpen = { state.isMinimized = false }, onQuit = { quit() }) }
        Window(
            onCloseRequest = { if (SessionService.activeCount() > 0 && smokeFile == null) confirmExit = true else quit() },
            state = state, title = "SysAdmin Pro", icon = painterResource("icon.png"),
            onPreviewKeyEvent = { e ->
                if (e.type == KeyEventType.KeyDown && e.isCtrlPressed && e.key == Key.Tab) {
                    val ids = Graph.ssh.sessions.value.map { it.id } + Graph.vnc.sessions.value.map { it.id }
                    if (ids.isNotEmpty()) {
                        val i = ids.indexOf(Nav.activeSession.value)
                        Nav.activeSession.value = ids[(i + if (e.isShiftPressed) ids.size - 1 else 1).mod(ids.size)]
                        Nav.go(Screen.SESSIONS)
                    }
                    true
                } else false
            },
        ) {
            LaunchedEffect(Unit) { Alerts.windowFocused = { window.isFocused } }
            LaunchedEffect(state.isMinimized) { if (state.isMinimized && Graph.settings.value.lockOnBackground) Graph.vault.lock() }
            val settings by Graph.settings.state.collectAsState()
            val dark = when (settings.theme) { "light" -> false; "system" -> !isLightSystemTheme(); else -> true }
            AppTheme(dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Shell() }
                GlobalDialogs()
                if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false }, title = { Text("Close SysAdmin Pro?") },
                    text = { Text("${SessionService.activeCount()} session(s) or tunnel(s) are still open and will be disconnected.") },
                    confirmButton = { Button(onClick = { quit() }) { Text("Close") } },
                    dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Cancel") } })
            }
            if (smokeFile != null) LaunchedEffect(Unit) { runSmoke(smokeFile); quit() }
        }
    }
}

private fun isLightSystemTheme(): Boolean = try {
    val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme").start()
    val out = p.inputStream.bufferedReader().readText(); p.waitFor()
    out.contains("0x1")
} catch (_: Exception) { false }

@Composable
private fun Shell() {
    val screen by Nav.screen.collectAsState()
    val ssh by Graph.ssh.sessions.collectAsState()
    val vnc by Graph.vnc.sessions.collectAsState()
    val unlocked by Graph.vault.unlocked.collectAsState()
    val toast by Toasts.message.collectAsState()
    LaunchedEffect(toast) { if (toast != null) { delay(4000); Toasts.message.value = null } }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(220.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface).padding(vertical = 12.dp)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource("icon.png"), null, Modifier.size(30.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("SysAdmin Pro", fontWeight = FontWeight.Bold)
                    Text("for Windows", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(10.dp))
            Screen.entries.forEach { s ->
                val badge = when (s) { Screen.SESSIONS -> (ssh.size + vnc.size).takeIf { it > 0 }?.toString(); else -> null }
                NavigationDrawerItem(
                    label = { Text(s.label, fontSize = 14.sp) }, selected = s == screen, onClick = { Nav.go(s) },
                    icon = { Icon(s.icon, null) }, badge = badge?.let { { Text(it) } },
                    modifier = Modifier.padding(horizontal = 8.dp).height(42.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Dot(if (unlocked) C.warn else C.ok, 8); Spacer(Modifier.width(8.dp))
                Text(if (unlocked) "Vault unlocked" else "Vault locked", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            when (screen) {
                Screen.DASHBOARD -> DashboardScreen()
                Screen.CONNECTIONS -> ConnectionsScreen()
                Screen.SESSIONS -> SessionsScreen()
                Screen.FILES -> FilesScreen()
                Screen.TUNNELS -> TunnelsScreen()
                Screen.NETWORK -> NetworkScreen()
                Screen.SECURITY -> SecurityScreen()
                Screen.REPORTS -> ReportsScreen()
                Screen.BACKUP -> BackupScreen()
                Screen.VAULT -> VaultScreen()
                Screen.ACTIVITY -> ActivityScreen()
                Screen.SETTINGS -> SettingsScreen()
            }
            toast?.let { t ->
                Surface(Modifier.align(Alignment.BottomCenter).padding(20.dp), shape = MaterialTheme.shapes.medium, color = Color(0xFF1E293B), shadowElevation = 6.dp) {
                    Text(t, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun Image(p: androidx.compose.ui.graphics.painter.Painter, desc: String?, modifier: Modifier) =
    androidx.compose.foundation.Image(p, desc, modifier)

/**
 * Self-test used by CI on a real Windows runner: exercises DPAPI encryption, the database, Windows ICMP,
 * PDF report rendering and every screen, then writes "DONE OK".
 */
private suspend fun runSmoke(out: File) {
    out.writeText("SMOKE ${System.getProperty("os.name")} ${System.getProperty("java.version")}\n")
    fun log(s: String) = out.appendText(s + "\n")
    var ok = true
    suspend fun step(name: String, block: suspend () -> String) {
        try { log("PASS $name: ${block()}") } catch (e: Throwable) { ok = false; log("FAIL $name: ${e.javaClass.simpleName}: ${e.message}") }
    }
    step("dpapi") {
        val enc = Graph.crypto.encryptStorage("hello".toByteArray())
        check(String(Graph.crypto.decryptStorage(enc)) == "hello"); "storage key round-trip"
    }
    step("database") {
        val fid = Graph.folders.save(FolderEntity(name = "Smoke ${System.currentTimeMillis()}"))
        val cid = Graph.folders.saveConnection(ConnectionEntity(folderId = fid, type = "SSH", name = "smoke", host = "127.0.0.1", port = 22))
        check(Graph.db.connections().get(cid)?.name == "smoke")
        Graph.folders.delete(fid); "folder+connection insert/read/delete"
    }
    step("icmp-v4") {
        val ev = withTimeout(15_000) { NetTools.ping("127.0.0.1", 2, 0.3, 2, false).toList() }
        val n = ev.count { it is PingEvent.Reply }
        check(n >= 1) { "no replies: $ev" }; "$n replies from 127.0.0.1"
    }
    step("icmp-v6") {
        val ev = withTimeout(15_000) { NetTools.ping("::1", 2, 0.3, 2, true).toList() }
        "${ev.count { it is PingEvent.Reply }} replies from ::1"
    }
    step("traceroute") {
        val hops = withTimeout(20_000) { NetTools.traceroute("127.0.0.1", 3, false, false).toList() }
        check(hops.any { it.reached }) { "not reached: $hops" }; "${hops.size} hop(s)"
    }
    step("dns-system") { "servers ${com.sysadminpro.mobile.feature.network.WindowsNet.dnsServers()}" }
    step("report-pdf") {
        val files = Graph.reports.generate(ReportRequest(kind = ReportKind.INVENTORY, formats = setOf(ReportFormat.PDF, ReportFormat.XLSX, ReportFormat.HTML), title = "Smoke report"))
        files.forEach { check(it.length() > 500) { "${it.name} too small" } }
        files.joinToString { "${it.name} ${it.length()}B" }
    }
    for (s in Screen.entries) {
        step("screen-${s.name.lowercase()}") { withContext(Dispatchers.Main) { Nav.go(s) }; delay(900); "rendered" }
    }
    withContext(Dispatchers.Main) { Nav.go(Screen.DASHBOARD) }
    delay(500)
    log(if (ok) "DONE OK" else "DONE WITH FAILURES")
}
