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
import kotlinx.coroutines.flow.first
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
        val state = rememberWindowState(size = DpSize(1360.dp, 860.dp), position = WindowPosition(Alignment.Center),
            placement = if (smokeFile != null) WindowPlacement.Maximized else WindowPlacement.Floating)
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
            if (smokeFile != null) LaunchedEffect(Unit) { runSmoke(smokeFile, window); quit() }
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

/** Screenshot of the app window for CI review (only when SMOKE_SHOTS is set). */
private fun shot(window: java.awt.Window, name: String) {
    val dir = System.getenv("SMOKE_SHOTS") ?: return
    try {
        window.toFront()
        val img = java.awt.Robot().createScreenCapture(window.bounds)
        ImageIO.write(img, "png", File(dir, "$name.png").apply { parentFile.mkdirs() })
    } catch (_: Throwable) {}
}

/**
 * Self-test used by CI on a real Windows runner: exercises DPAPI encryption, the database, Windows ICMP,
 * PDF report rendering, every screen and — when a local OpenSSH server is provided — a real SSH terminal,
 * SFTP upload/download and an SSH tunnel. Writes "DONE OK" when everything passed.
 */
private suspend fun runSmoke(out: File, window: java.awt.Window) {
    out.writeText("SMOKE ${System.getProperty("os.name")} ${System.getProperty("java.version")}\n")
    fun log(s: String) = out.appendText(s + "\n")
    var ok = true
    suspend fun step(name: String, block: suspend () -> String) {
        try { log("PASS $name: ${block()}") } catch (e: Throwable) { ok = false; log("FAIL $name: ${e.javaClass.simpleName}: ${e.message}") }
    }
    // Non-interactive: approve vault unlocks and trust host keys.
    DeviceAuth.prompt = { _, _ -> true }
    val bg = CoroutineScope(Dispatchers.IO + SupervisorJob())
    bg.launch { com.sysadminpro.mobile.feature.ssh.HostKeyPrompter.request.collect { it?.result?.complete(true) } }
    delay(1500)

    step("dpapi") {
        val enc = Graph.crypto.encryptStorage("hello".toByteArray())
        check(String(Graph.crypto.decryptStorage(enc)) == "hello")
        val sec = Graph.crypto.encryptSecret("s3cret"); check(Graph.crypto.decryptSecret(sec) == "s3cret"); "storage + vault keys round-trip"
    }
    val fid = Graph.folders.save(FolderEntity(name = "Smoke test"))
    step("database") {
        val cid = Graph.folders.saveConnection(ConnectionEntity(folderId = fid, type = "SSH", name = "smoke", host = "127.0.0.1", port = 22))
        check(Graph.db.connections().get(cid)?.name == "smoke")
        Graph.db.connections().delete(cid); "connection insert/read/delete"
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

    val keyPath = System.getenv("SMOKE_SSH_KEY")
    val user = System.getenv("SMOKE_SSH_USER")
    if (!keyPath.isNullOrBlank() && !user.isNullOrBlank() && File(keyPath).exists()) {
        var conn: ConnectionEntity? = null
        step("vault-save-key") {
            check(Graph.vault.unlock())
            val credId = Graph.vault.save(com.sysadminpro.mobile.core.db.CredentialEntity(name = "Smoke key", type = "PRIVATE_KEY", username = user, requireAuth = false),
                File(keyPath).readText(), "")
            val id = Graph.folders.saveConnection(ConnectionEntity(folderId = fid, type = "SSH", name = "Local OpenSSH", host = "127.0.0.1", port = 22,
                username = user, authType = "KEY", credentialId = credId, os = "Windows", environment = "ci"))
            conn = Graph.db.connections().get(id); "credential $credId, connection $id"
        }
        val c = conn
        if (c != null) {
            step("ssh-terminal") {
                withContext(Dispatchers.Main) { desk.ui.Launcher.open(c) }
                val s = Graph.ssh.get(Nav.activeSession.value ?: error("no session")) ?: error("session missing")
                val st = withTimeout(40_000) { s.state.first { it !is com.sysadminpro.mobile.feature.ssh.SshState.Connecting } }
                check(st == com.sysadminpro.mobile.feature.ssh.SshState.Connected) { "state $st" }
                delay(2500)
                s.write("echo SMOKE_%COMPUTERNAME%_OK\r".toByteArray())
                delay(1500)
                s.write("powershell -NoProfile -Command \"Write-Host 'red' -ForegroundColor Red -NoNewline; Write-Host ' green' -ForegroundColor Green -NoNewline; Write-Host ' blue' -ForegroundColor Blue\"\r".toByteArray())
                withTimeout(20_000) { while (!s.emulator.screenText().contains("_OK")) delay(300) }
                delay(4000)
                shot(window, "10_terminal")
                "connected as $user, ${s.emulator.cols}x${s.emulator.rows}, prompt rendered"
            }
            step("sftp") {
                val sc = Graph.transfers.acquire(c)
                try {
                    val home = withContext(Dispatchers.IO) { sc.browser.canonicalize(".") }
                    val tmp = File.createTempFile("smoke", ".bin").apply { writeBytes(ByteArray(3_000_000) { (it % 251).toByte() }) }
                    Graph.transfers.upload(c, tmp, home)
                    withTimeout(60_000) { while (Graph.transfers.items.value.none { it.state.value.name == tmp.name && it.state.value.status == desk.files.TransferRecord.DONE }) {
                        Graph.transfers.items.value.firstOrNull { it.state.value.status == desk.files.TransferRecord.FAILED }?.let { error("upload failed: ${it.state.value.error}") }
                        delay(300) } }
                    val dl = java.nio.file.Files.createTempDirectory("smokedl").toFile()
                    Graph.transfers.download(c, "${home.trimEnd('/')}/${tmp.name}", tmp.length(), dl)
                    val got = File(dl, tmp.name)
                    withTimeout(60_000) { while (Graph.transfers.items.value.none { it.state.value.localPath == got.absolutePath && it.state.value.status == desk.files.TransferRecord.DONE }) {
                        Graph.transfers.items.value.firstOrNull { it.state.value.status == desk.files.TransferRecord.FAILED }?.let { error("download failed: ${it.state.value.error}") }
                        delay(300) } }
                    check(got.readBytes().contentEquals(tmp.readBytes())) { "content mismatch" }
                    "3 MB round-trip via $home"
                } finally { Graph.transfers.release(c.id) }
            }
            step("files-screen") {
                withContext(Dispatchers.Main) { Nav.filesConnection.value = c.id; Nav.go(Screen.FILES) }
                delay(5000); shot(window, "11_files"); "listed"
            }
            step("tunnel") {
                val rule = com.sysadminpro.mobile.core.db.TunnelRule(type = "LOCAL", name = "SSH loopback", bindHost = "127.0.0.1", bindPort = 22022, destHost = "127.0.0.1", destPort = 22)
                Graph.tunnels.saveRules(c, listOf(rule))
                val fresh = Graph.db.connections().get(c.id)!!
                var err: String? = null
                Graph.tunnels.start(fresh, listOf(rule)) { err = it }
                withTimeout(30_000) {
                    while (Graph.tunnels.group(c.id)?.states?.value?.get(rule.id)?.status != com.sysadminpro.mobile.feature.tunnels.TunnelStatus.ACTIVE) {
                        err?.let { error(it) }; delay(300)
                    }
                }
                val banner = withContext(Dispatchers.IO) {
                    java.net.Socket("127.0.0.1", 22022).use { sock -> sock.soTimeout = 10_000; sock.getInputStream().bufferedReader().readLine() }
                }
                check(banner.startsWith("SSH-")) { "banner $banner" }
                withContext(Dispatchers.Main) { Nav.tunnelConnection.value = c.id; Nav.go(Screen.TUNNELS) }
                delay(2500); shot(window, "12_tunnels")
                Graph.tunnels.stopAll(c.id)
                "forwarded 127.0.0.1:22022 → sshd ($banner)"
            }
        }
    } else log("SKIP ssh: no local OpenSSH server")

    var n = 0
    for (s in Screen.entries) {
        step("screen-${s.name.lowercase()}") {
            withContext(Dispatchers.Main) { Nav.go(s) }; delay(1500)
            n++; shot(window, "%02d_%s".format(n, s.name.lowercase())); "rendered"
        }
    }
    withContext(Dispatchers.Main) { Nav.go(Screen.DASHBOARD) }
    delay(500)
    Graph.ssh.sessions.value.forEach { Graph.ssh.close(it) }
    bg.cancel()
    log(if (ok) "DONE OK" else "DONE WITH FAILURES")
}
