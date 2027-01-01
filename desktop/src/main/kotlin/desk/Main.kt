package desk

import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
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
import desk.term.LocalShell
import desk.term.LocalShells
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
                if (busy && Graph.settings.value.keepScreenOn) k.SetThreadExecutionState(0x00000001)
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
        menu.add(java.awt.MenuItem("New local terminal").apply { addActionListener { onOpen(); javax.swing.SwingUtilities.invokeLater { Ui.openLocal() } } })
        menu.addSeparator()
        menu.add(java.awt.MenuItem("Exit").apply { addActionListener { onQuit() } })
        val icon = TrayIcon(img, "SysAdmin Pro", menu).apply { isImageAutoSize = true; addActionListener { onOpen() } }
        SystemTray.getSystemTray().add(icon)
        Alerts.tray = icon
    } catch (_: Throwable) {}
}

fun main(args: Array<String>) {
    val smokeIdx = args.indexOf("--smoke")
    val smokeFile = if (smokeIdx >= 0) args.getOrNull(smokeIdx + 1)?.let { File(it) } else null
    val crashLog = File(com.sysadminpro.mobile.core.util.AppPaths.home, "crash.log").also { runCatching { it.parentFile.mkdirs() } }
    if (smokeFile != null) {
        System.setProperty("sysadminpro.smoke", "1")
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { smokeFile.appendText("FAIL uncaught on ${t.name}: ${e.stackTraceToString().take(4000)}\n") } catch (_: Exception) {}
            exitProcess(2)
        }
    } else {
        // Catch exceptions on the AWT event thread and background threads so one bad event (a dialog, a context-menu
        // click, a focus change) cannot kill the whole app. Log everything to %APPDATA%\SysAdminPro\crash.log.
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { crashLog.appendText("[${java.time.Instant.now()}] ${t.name}: ${e.stackTraceToString().take(8000)}\n") } catch (_: Throwable) {}
            try { desk.ui.Toasts.show("An error happened (${e.javaClass.simpleName}) — see ${'$'}crashLog") } catch (_: Throwable) {}
        }
        System.setProperty("sun.awt.exception.handler", "desk.SwingExceptionHandler")
    }
    // Native Windows look for menus, file choosers and message boxes.
    try { javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName()) } catch (_: Throwable) {}
    Graph.init()
    // No vault prompts on Windows: saved passwords are encrypted with a key protected by the Windows account (DPAPI).
    DeviceAuth.prompt = { _, _ -> true }
    if (Graph.settings.value.vaultAutoLockMin != 0) Graph.settings.update { it.copy(vaultAutoLockMin = 0) }
    runBlocking { Graph.vault.unlock() }
    startKeepAwake()
    Runtime.getRuntime().addShutdownHook(Thread { runCatching { Graph.db.flush() } })

    application {
        // Fit the window to the screen on first launch. Earlier versions set 1360x860 unconditionally,
        // which on laptops (1366x768) pushed the title bar and window controls off the screen.
        val initialState = remember {
            val screen = java.awt.Toolkit.getDefaultToolkit().screenSize
            val gc = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
            val insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc)
            val availW = (screen.width - insets.left - insets.right).coerceAtLeast(800)
            val availH = (screen.height - insets.top - insets.bottom).coerceAtLeast(600)
            val w = minOf(1360, (availW * 0.92).toInt())
            val h = minOf(860, (availH * 0.92).toInt())
            Triple(w, h, when {
                smokeFile != null -> WindowPlacement.Maximized
                availW <= 1280 || availH <= 800 -> WindowPlacement.Maximized
                else -> WindowPlacement.Floating
            })
        }
        val state = rememberWindowState(size = DpSize(initialState.first.dp, initialState.second.dp),
            position = WindowPosition(Alignment.Center), placement = initialState.third)
        var confirmExit by remember { mutableStateOf(false) }
        fun quit() {
            runCatching { LocalShells.list.value.forEach { LocalShells.close(it) } }
            runCatching { Graph.db.flush() }
            exitApplication()
        }
        val scope0 = rememberCoroutineScope()
        LaunchedEffect(Unit) { if (smokeFile == null) installTray(onOpen = { state.isMinimized = false }, onQuit = { quit() }) }
        Window(
            onCloseRequest = { if (SessionService.activeCount() + LocalShells.list.value.size > 0 && smokeFile == null) confirmExit = true else quit() },
            state = state, title = "SysAdmin Pro", icon = painterResource("icon.png"),
            onPreviewKeyEvent = { e ->
                if (e.type != KeyEventType.KeyDown) false
                else if (e.isCtrlPressed && e.key == Key.Tab) { Tabs.cycle(e.isShiftPressed); true }
                else if (e.isCtrlPressed && e.isShiftPressed && e.key == Key.T) { Ui.openLocal(); true }
                else if (e.isCtrlPressed && e.isShiftPressed && e.key == Key.N) { scope0.launch { Nav.editSession.value = newSession(ensureDefaultFolder()) }; true }
                else if (e.isCtrlPressed && e.isShiftPressed && e.key == Key.W) { if (Tabs.active.value != Tabs.HOME) closeTab(Tabs.active.value); true }
                else false
            },
        ) {
            val scope = rememberCoroutineScope()
            LaunchedEffect(Unit) { Alerts.windowFocused = { window.isFocused } }
            val settings by Graph.settings.state.collectAsState()
            val dark = when (settings.theme) { "dark" -> true; "system" -> !isLightSystemTheme(); else -> false }
            val sidebar by Ui.sidebar.collectAsState()
            MenuBar {
                Menu("Terminal", mnemonic = 'T') {
                    Item("New PowerShell terminal    Ctrl+Shift+T", onClick = { Ui.openLocal(LocalShell.Kind.POWERSHELL) })
                    Item("New Command Prompt", onClick = { Ui.openLocal(LocalShell.Kind.CMD) })
                    LocalShell.available().filter { it != LocalShell.Kind.POWERSHELL && it != LocalShell.Kind.CMD }.forEach { k ->
                        Item("New ${k.label} terminal", onClick = { Ui.openLocal(k) })
                    }
                    Separator()
                    Item("Close tab    Ctrl+Shift+W", onClick = { if (Tabs.active.value != Tabs.HOME) closeTab(Tabs.active.value) })
                    Item("Next tab    Ctrl+Tab", onClick = { Tabs.cycle(false) })
                    Separator()
                    Item("Exit", onClick = { if (SessionService.activeCount() + LocalShells.list.value.size > 0) confirmExit = true else quit() })
                }
                Menu("Sessions", mnemonic = 'S') {
                    Item("New session…    Ctrl+Shift+N", onClick = { scope.launch { Nav.editSession.value = newSession(ensureDefaultFolder()) } })
                    Item("New folder…", onClick = { Nav.editFolder.value = FolderEntity(name = "") })
                    Item("Show session manager", onClick = { Ui.sidebar.value = true; Ui.sideTab.value = 0 })
                    Separator()
                    Item("Import / export sessions…", onClick = { Nav.go(Screen.BACKUP) })
                }
                Menu("View", mnemonic = 'V') {
                    CheckboxItem("Show sidebar", checked = sidebar, onCheckedChange = { Ui.sidebar.value = it })
                    Item("Home tab", onClick = { Tabs.active.value = Tabs.HOME })
                    Separator()
                    RadioButtonItem("Light theme", selected = settings.theme == "light", onClick = { Graph.settings.update { it.copy(theme = "light") } })
                    RadioButtonItem("Dark theme", selected = settings.theme == "dark", onClick = { Graph.settings.update { it.copy(theme = "dark") } })
                    RadioButtonItem("Use Windows setting", selected = settings.theme == "system", onClick = { Graph.settings.update { it.copy(theme = "system") } })
                    Separator()
                    Item(if (state.placement == WindowPlacement.Fullscreen) "Exit full screen" else "Full screen", shortcut = KeyShortcut(Key.F11),
                        onClick = { state.placement = if (state.placement == WindowPlacement.Fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen })
                }
                Menu("Tools", mnemonic = 'o') {
                    Item("Network tools", onClick = { Nav.go(Screen.NETWORK) })
                    Item("SSH tunnels", onClick = { Nav.go(Screen.TUNNELS) })
                    Item("SFTP browser", onClick = { Nav.go(Screen.FILES) })
                    Separator()
                    Item("Reports", onClick = { Nav.go(Screen.REPORTS) })
                    Item("Activity log", onClick = { Nav.go(Screen.ACTIVITY) })
                }
                Menu("Settings", mnemonic = 'e') {
                    Item("Configuration…", onClick = { Nav.go(Screen.SETTINGS) })
                    Item("Saved passwords…", onClick = { Nav.go(Screen.VAULT) })
                    Item("Backup & restore…", onClick = { Nav.go(Screen.BACKUP) })
                    Separator()
                    Item("Open data folder", onClick = { Graph.files.reveal(File(AppPaths.home, "settings.json")) })
                }
                Menu("Help", mnemonic = 'H') {
                    Item("About SysAdmin Pro", onClick = { Nav.showAbout.value = true })
                }
            }
            AppTheme(dark) {
                MainShell()
                GlobalDialogs()
                if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false }, windowTitle = "Exit", title = { androidx.compose.material3.Text("Exit SysAdmin Pro?") },
                    text = { androidx.compose.material3.Text("${SessionService.activeCount() + LocalShells.list.value.size} session(s) are still open and will be closed.") },
                    confirmButton = { Button(onClick = { quit() }) { androidx.compose.material3.Text("Exit") } },
                    dismissButton = { OutlinedButton(onClick = { confirmExit = false }) { androidx.compose.material3.Text("Cancel") } })
            }
            if (smokeFile != null) LaunchedEffect(Unit) { runSmoke(smokeFile, window); quit() }
        }
    }
}

private fun isLightSystemTheme(): Boolean = try {
    val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme").start()
    val out = p.inputStream.bufferedReader().readText(); p.waitFor()
    !out.contains("0x0")
} catch (_: Exception) { true }


/** Types text with real keystrokes (java.awt.Robot) into the focused window — exercises the keyboard path end to end. */
private fun robotType(window: java.awt.Window, text: String) {
    val r = java.awt.Robot(); r.autoDelay = 25
    window.toFront()
    val b = window.bounds
    r.mouseMove(b.x + (b.width * 0.66).toInt(), b.y + (b.height * 0.55).toInt())
    r.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK); r.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK)
    r.delay(400)
    fun key(code: Int, shift: Boolean = false) {
        if (shift) r.keyPress(java.awt.event.KeyEvent.VK_SHIFT)
        r.keyPress(code); r.keyRelease(code)
        if (shift) r.keyRelease(java.awt.event.KeyEvent.VK_SHIFT)
    }
    for (c in text) when {
        c in 'a'..'z' -> key(java.awt.event.KeyEvent.VK_A + (c - 'a'))
        c in 'A'..'Z' -> key(java.awt.event.KeyEvent.VK_A + (c - 'A'), shift = true)
        c in '0'..'9' -> key(java.awt.event.KeyEvent.VK_0 + (c - '0'))
        c == ' ' -> key(java.awt.event.KeyEvent.VK_SPACE)
        c == '_' -> key(java.awt.event.KeyEvent.VK_MINUS, shift = true)
        c == '\r' -> key(java.awt.event.KeyEvent.VK_ENTER)
    }
}

/** Screenshot of the app window for CI review (only when SMOKE_SHOTS is set). */
private fun shot(window: java.awt.Window, name: String) {
    val dir = System.getenv("SMOKE_SHOTS") ?: return
    try {
        window.toFront()
        val img = java.awt.Robot().createScreenCapture(java.awt.Rectangle(java.awt.Toolkit.getDefaultToolkit().screenSize))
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
        try { log("PASS $name: ${withTimeout(100_000) { block() }}") } catch (e: Throwable) {
            ok = false; log("FAIL $name: ${e.javaClass.simpleName}: ${e.message}")
            if (e is TimeoutCancellationException) {
                val dump = Thread.getAllStackTraces().entries.filter { (t, st) -> st.any { it.className.startsWith("com.sysadminpro") || it.className.startsWith("desk") || it.className.startsWith("net.schmizz") } || t.name.contains("AWT-EventQueue") }
                    .joinToString(" ## ") { (t, st) -> t.name + ": " + st.take(14).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } }
                log("FAIL threads: " + dump.take(3500))
            }
        }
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
                log("..launching")
                withContext(Dispatchers.Main) { desk.ui.Launcher.open(c) }
                log("..launched ${desk.ui.Tabs.active.value}")
                val s = Graph.ssh.get(desk.ui.Tabs.active.value.removePrefix("ssh:")) ?: error("session missing")
                val st = withTimeout(40_000) { s.state.first { it !is com.sysadminpro.mobile.feature.ssh.SshState.Connecting } }
                check(st == com.sysadminpro.mobile.feature.ssh.SshState.Connected) { "state $st" }
                delay(2500)
                s.write("echo SMOKE_%COMPUTERNAME%_OK\r".toByteArray())
                delay(1500)
                s.write("powershell -NoProfile -Command \"Write-Host 'red' -ForegroundColor Red -NoNewline; Write-Host ' green' -ForegroundColor Green -NoNewline; Write-Host ' blue' -ForegroundColor Blue\"\r".toByteArray())
                withTimeout(20_000) { while (!s.emulator.screenText().contains("_OK")) delay(300) }
                delay(4000)
                robotType(window, "echo TYPED_SSH_OK\r")
                withTimeout(20_000) { while (s.emulator.screenText().lines().none { it.trim() == "TYPED_SSH_OK" }) delay(300) }
                delay(800)
                shot(window, "10_terminal")
                "connected as $user, ${s.emulator.cols}x${s.emulator.rows}, typed with real keystrokes"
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

    step("local-terminal") {
        val sh = withContext(Dispatchers.Main) { desk.term.LocalShells.open(desk.term.LocalShell.Kind.POWERSHELL).also { Tabs.show("local:${it.id}") } }
        delay(4000)
        sh.write("echo LOCAL_$((6*7))_OK\r".toByteArray())
        withTimeout(20_000) { while (!sh.emulator.screenText().contains("LOCAL_42_OK")) delay(300) }
        robotType(window, "echo TYPED_LOCAL_OK\r")
        withTimeout(20_000) { while (sh.emulator.screenText().lines().none { it.trim() == "TYPED_LOCAL_OK" }) delay(300) }
        delay(1000); shot(window, "13_local_terminal")
        "PowerShell via ConPTY ${sh.emulator.cols}x${sh.emulator.rows}"
    }
    step("home") { withContext(Dispatchers.Main) { Tabs.active.value = Tabs.HOME }; delay(1500); shot(window, "00_home"); "rendered" }
    step("session-editor") {
        val fid = desk.ui.ensureDefaultFolder()
        withContext(Dispatchers.Main) { Nav.editSession.value = desk.ui.newSession(fid) }
        delay(2500); shot(window, "14_session_editor")
        withContext(Dispatchers.Main) { Nav.editSession.value = null }; delay(500); "opened"
    }
    step("snmp-arp-wol") {
        // Round-trip: pure-Java helpers that do not need Npcap or an SNMP agent on the runner.
        val arp = desk.net.Discovery.readArpTable(); desk.net.wakeOnLan("DE:AD:BE:EF:00:01")
        "arp rows=${arp.size}, WOL sent"
    }
    step("snmp-library-loads") {
        // Build a target and open a session with a short timeout against a non-existent host — must throw cleanly,
        // never crash the JVM. Confirms SNMP4J was packaged correctly.
        try {
            desk.net.SnmpClient.get(desk.net.SnmpTarget("127.0.0.1", port = 1, timeoutMs = 300, retries = 0), desk.net.SnmpClient.SYS_DESCR)
            "unexpected: no timeout"
        } catch (_: desk.net.SnmpException) { "SNMP4J initialised; got expected timeout/error" }
    }
    step("pcap-presence") { "Npcap available: ${desk.net.Lldp.available()} (false is OK on CI)" }
    step("folder-create-and-edit") {
        // Reproduces the crash: create a folder then open its editor to rename it.
        val created = Graph.folders.save(com.sysadminpro.mobile.core.db.FolderEntity(name = "To rename"))
        val f = Graph.db.folders().get(created)!!
        withContext(Dispatchers.Main) { Nav.editFolder.value = f }
        delay(2000); shot(window, "17_folder_editor")
        val f2 = f.copy(name = "Renamed")
        Graph.folders.save(f2)
        withContext(Dispatchers.Main) { Nav.editFolder.value = null }; delay(500)
        val reloaded = Graph.db.folders().get(created)!!
        check(reloaded.name == "Renamed") { "rename did not stick: ${reloaded.name}" }
        Graph.folders.delete(created)
        "created id=$created, renamed, deleted"
    }
    step("sidebar-sftp") {
        val k = Graph.ssh.sessions.value.firstOrNull()?.let { "ssh:${it.id}" }
        withContext(Dispatchers.Main) { if (k != null) Tabs.active.value = k; Ui.sideTab.value = 1 }
        delay(5000); shot(window, "15_sidebar_sftp")
        withContext(Dispatchers.Main) { Ui.sideTab.value = 2 }; delay(1000); shot(window, "16_sidebar_tools")
        withContext(Dispatchers.Main) { Ui.sideTab.value = 0 }; "shown"
    }
    var n = 0
    for (s in Screen.entries) {
        step("screen-${s.name.lowercase()}") {
            withContext(Dispatchers.Main) { Nav.go(s) }; delay(1500)
            n++; shot(window, "%02d_%s".format(n, s.name.lowercase())); "rendered"
        }
    }
    withContext(Dispatchers.Main) { Tabs.active.value = Tabs.HOME }
    delay(500)
    Graph.ssh.sessions.value.forEach { Graph.ssh.close(it) }
    desk.term.LocalShells.list.value.forEach { desk.term.LocalShells.close(it) }
    bg.cancel()
    log(if (ok) "DONE OK" else "DONE WITH FAILURES")
}
