package com.sysadminpro.mobile.feature.ssh

import android.content.Context
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AuthType
import com.sysadminpro.mobile.core.db.CommandHistoryEntity
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.net.Alerts
import com.sysadminpro.mobile.core.net.NetworkMonitor
import com.sysadminpro.mobile.proto.mosh.MoshBootstrap
import com.sysadminpro.mobile.proto.mosh.MoshClient
import com.sysadminpro.mobile.proto.telnet.TelnetClient
import kotlinx.coroutines.flow.first
import net.schmizz.sshj.connection.channel.direct.Session.Command
import com.sysadminpro.mobile.core.db.KnownHostEntity
import com.sysadminpro.mobile.core.db.TerminalLogEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.KeystoreCrypto
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.AppFiles
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.session.SessionService
import com.sysadminpro.mobile.feature.terminal.TerminalClient
import com.sysadminpro.mobile.feature.terminal.TerminalEmulator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.AuthPublickey
import net.schmizz.sshj.userauth.method.PasswordResponseProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.security.PublicKey
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class HostKeyRequest(
    val host: String, val port: Int, val keyType: String, val fingerprint: String,
    val previousFingerprint: String?, val result: CompletableDeferred<Boolean>,
)

/** Pending host-key decisions shown as a dialog by the UI. */
object HostKeyPrompter {
    private val _request = MutableStateFlow<HostKeyRequest?>(null)
    val request: StateFlow<HostKeyRequest?> = _request.asStateFlow()
    suspend fun ask(r: HostKeyRequest): Boolean {
        _request.value = r
        return try { r.result.await() } finally { _request.value = null }
    }
}

sealed class SshState {
    data object Connecting : SshState()
    data object Connected : SshState()
    data class Disconnected(val reason: String) : SshState()
    data class Failed(val message: String) : SshState()
}

class NeedsPasswordException(val connection: ConnectionEntity) : Exception("Password required for ${connection.name}")

data class ExecResult(val command: String, val stdout: String, val stderr: String, val exitCode: Int?)

private class OneOffPassword(private val pw: String) : PasswordFinder {
    override fun reqPassword(resource: Resource<*>?): CharArray = pw.toCharArray()
    override fun shouldRetry(resource: Resource<*>?): Boolean = false
}

class SshSession(
    val id: String,
    val connection: ConnectionEntity,
    val emulator: TerminalEmulator,
) : TerminalClient {
    val state = MutableStateFlow<SshState>(SshState.Connecting)
    val title = MutableStateFlow(connection.name)
    /** Transport type: SSH, MOSH or TELNET. */
    val protocol: String get() = connection.type
    /** Transient status line (Mosh contact state, reconnect countdown…). */
    val note = MutableStateFlow<String?>(null)
    @Volatile var userClosed = false
    var reconnectAttempts = 0
    internal var oneTimePassword: String? = null
    internal var closer: () -> Unit = {}
    var mosh: MoshClient? = null; internal set
    var telnet: TelnetClient? = null; internal set
    var client: SSHClient? = null
    var session: Session? = null
    var shell: Session.Shell? = null
    var output: OutputStream? = null
    var readJob: Job? = null
    val startedAt = System.currentTimeMillis()
    @Volatile var lastActivity = System.currentTimeMillis()
    val log = StringBuilder()
    var onScreenUpdate: () -> Unit = {}
    internal var writer: (ByteArray) -> Unit = {}
    internal var resizer: (Int, Int) -> Unit = { _, _ -> }

    override fun write(data: ByteArray) { lastActivity = System.currentTimeMillis(); writer(data) }
    override fun resize(cols: Int, rows: Int) = resizer(cols, rows)
}

@Singleton
class SshManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val vault: VaultRepository,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
    private val files: AppFiles,
    private val crypto: KeystoreCrypto,
    private val network: NetworkMonitor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _sessions = MutableStateFlow<List<SshSession>>(emptyList())
    val sessions: StateFlow<List<SshSession>> = _sessions.asStateFlow()

    init {
        SessionService.providers.add { _sessions.value.size }
        // Roaming: Mosh follows the device to the new network; dropped SSH/Telnet sessions reconnect if enabled.
        scope.launch {
            network.changes.collect { what ->
                _sessions.value.forEach { s ->
                    s.mosh?.let { m -> m.hop(); if (what != "online") s.note.value = "Network changed to $what — resynchronising…" }
                }
            }
        }
        // Idle session timeout watcher
        scope.launch {
            while (isActive) {
                delay(30_000)
                val limit = settings.value.sessionTimeoutMin * 60_000L
                if (limit > 0) {
                    val now = System.currentTimeMillis()
                    _sessions.value.filter { it.state.value == SshState.Connected && now - it.lastActivity > limit }
                        .forEach { it.userClosed = true; disconnect(it, "Session timed out after ${settings.value.sessionTimeoutMin} min idle") }
                }
            }
        }
    }

    fun get(id: String) = _sessions.value.firstOrNull { it.id == id }

    /** Hook for features that start with an SSH session (auto-start tunnels). Receives the profile and one-time password. */
    var onSshConnected: (ConnectionEntity, String?) -> Unit = { _, _ -> }

    private fun hostKeyVerifier(): HostKeyVerifier = object : HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean = runBlocking {
            val type = KeyType.fromKey(key).toString()
            val fp = fingerprint(key)
            val known = db.knownHosts().get(hostname, port)
            when {
                known != null && known.fingerprint == fp -> true
                else -> {
                    val accepted = HostKeyPrompter.ask(HostKeyRequest(hostname, port, type, fp, known?.fingerprint, CompletableDeferred()))
                    if (accepted) db.knownHosts().upsert(KnownHostEntity(hostname, port, type, fp))
                    accepted
                }
            }
        }
        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = runBlocking {
            db.knownHosts().get(hostname, port)?.let { listOf(it.keyType) } ?: emptyList()
        }
    }

    /** Builds and authenticates an SSH client for [c]. Caller must close it. */
    suspend fun connectClient(c: ConnectionEntity, oneTimePassword: String? = null): SSHClient = withContext(Dispatchers.IO) {
        val host = Fmt.cleanHost(c.host)
        // Windows behaviour with VPNs: when a socket is being set up at the exact moment the VPN adapter or routing
        // table changes, the initial socket-options call (getsockopt) can fail with "Permission denied: getsockopt"
        // even though nothing is wrong with the server. Retry such failures once with a short backoff.
        var lastError: Exception? = null
        repeat(3) { attempt ->
            val client = SSHClient(DefaultConfig())
            client.addHostKeyVerifier(hostKeyVerifier())
            client.connectTimeout = c.timeoutSec * 1000
            client.timeout = 0
            try {
                return@withContext authAndReturn(client, c, host, oneTimePassword)
            } catch (e: Exception) {
                try { client.disconnect() } catch (_: Exception) {}
                lastError = e
                if (!isTransientSocketGlitch(e) || attempt == 2) throw e
                // Give Windows a moment to settle the routing table after the VPN change before the next attempt.
                kotlinx.coroutines.delay(600L)
            }
        }
        throw lastError ?: IllegalStateException("Connection failed")
    }

    private suspend fun authAndReturn(client: SSHClient, c: ConnectionEntity, host: String, oneTimePassword: String?): SSHClient {
        try {
            client.connect(host, c.port)
            if (c.keepAliveSec > 0) client.connection.keepAlive.keepAliveInterval = c.keepAliveSec
            val secret = c.credentialId?.let { vault.reveal(it, c.folderId) }
            val user = c.username.ifBlank { secret?.username ?: "" }
            when (c.authType) {
                AuthType.KEY -> {
                    val key = secret?.secret ?: throw IllegalStateException("No private key stored in the vault for this profile")
                    val finder = secret.passphrase.takeIf { it.isNotEmpty() }?.let { OneOffPassword(it) }
                    val kp = client.loadKeys(key, null, finder)
                    client.auth(user, AuthPublickey(kp))
                }
                AuthType.PASSWORD -> {
                    val pw = oneTimePassword ?: secret?.secret ?: throw NeedsPasswordException(c)
                    val finder = OneOffPassword(pw)
                    client.auth(user, AuthPassword(finder), AuthKeyboardInteractive(PasswordResponseProvider(finder)))
                }
                else -> client.auth(user, AuthKeyboardInteractive(PasswordResponseProvider(OneOffPassword(oneTimePassword ?: ""))))
            }
            return client
        } catch (e: Exception) {
            try { client.disconnect() } catch (_: Exception) {}
            throw e
        }
    }

    /** Opens an interactive terminal session. Returns the session id immediately; state updates asynchronously. */
    fun open(c: ConnectionEntity, oneTimePassword: String? = null, existing: SshSession? = null): SshSession {
        val s = existing ?: SshSession(
            UUID.randomUUID().toString(), c,
            TerminalEmulator(80, 24, settings.value.scrollback),
        )
        if (existing == null) {
            s.emulator.onResponse = { resp -> s.write(resp) }
            s.emulator.onTitle = { t -> s.title.value = t.ifBlank { c.name } }
            _sessions.update { it + s }
        }
        s.state.value = SshState.Connecting
        s.userClosed = false
        if (oneTimePassword != null) s.oneTimePassword = oneTimePassword
        SessionService.refresh(context)
        scope.launch {
            when (c.type) {
                ConnType.TELNET -> connectTelnet(s)
                ConnType.MOSH -> connectMosh(s, s.oneTimePassword)
                else -> connectInteractive(s, s.oneTimePassword)
            }
        }
        return s
    }

    private fun onConnected(s: SshSession, what: String) {
        val c = s.connection
        s.state.value = SshState.Connected
        s.reconnectAttempts = 0
        s.note.value = null
        scope.launch {
            db.connections().markConnected(c.id, System.currentTimeMillis())
            db.connections().updateStatus(c.id, "ONLINE", System.currentTimeMillis(), null)
        }
        activity.log(if (c.type == ConnType.SSH) ActivityType.SSH_CONNECT else ActivityType.REMOTE_CONNECT, what,
            folderId = c.folderId, connectionId = c.id, connectionType = c.type, server = c.name)
    }

    private fun onConnectFailed(s: SshSession, e: Exception) {
        val c = s.connection
        val msg = friendly(e)
        s.state.value = SshState.Failed(msg)
        scope.launch { db.connections().updateStatus(c.id, "OFFLINE", System.currentTimeMillis(), null) }
        activity.log(ActivityType.CONNECTION_FAILURE, "${ConnType.label(c.type)} to ${c.host}:${c.port} failed: $msg", status = "FAILURE",
            folderId = c.folderId, connectionId = c.id, connectionType = c.type, server = c.name)
        maybeAutoReconnect(s)
    }

    private suspend fun connectTelnet(s: SshSession) {
        val c = s.connection
        val ex = ConnExtras.of(c)
        try {
            val t = TelnetClient(Fmt.cleanHost(c.host), c.port, ex.telnetTermType.ifBlank { "XTERM-256COLOR" }, s.emulator.cols, s.emulator.rows)
            withContext(Dispatchers.IO) { t.connect(c.timeoutSec * 1000) }
            s.telnet = t
            t.onData = { b, n ->
                s.lastActivity = System.currentTimeMillis()
                s.emulator.append(b, n)
                if (c.loggingEnabled && s.log.length < MAX_LOG) synchronized(s.log) { s.log.append(stripAnsi(String(b, 0, n, Charsets.UTF_8))) }
                s.onScreenUpdate()
            }
            t.onClosed = { reason -> if (reason.contains("closed by remote")) s.userClosed = true; scope.launch { disconnect(s, reason) } }
            s.writer = { data -> scope.launch { t.send(data) } }
            s.resizer = { cols, rows -> scope.launch { t.resize(cols, rows) } }
            s.closer = { t.close("Closed") }
            s.emulator.append(TELNET_WARNING.toByteArray())
            onConnected(s, "Telnet session opened to ${c.host}:${c.port} (unencrypted)")
            t.start()
            s.onScreenUpdate()
        } catch (e: Exception) { onConnectFailed(s, e) }
    }

    private suspend fun connectMosh(s: SshSession, oneTimePassword: String?) {
        val c = s.connection
        val ex = ConnExtras.of(c)
        try {
            s.note.value = "Starting mosh-server over SSH…"
            val client = connectClient(c, oneTimePassword)
            val (info, address) = try {
                val (out, exit) = execUntil(client, MoshBootstrap.buildCommand(ex.moshCommand, ex.moshPorts), 25) { it.contains("MOSH CONNECT") }
                MoshBootstrap.parse(out, exit) to client.remoteAddress
            } finally { try { client.disconnect() } catch (_: Exception) {} }
            val m = MoshClient(address, info.port, info.key, s.emulator.cols, s.emulator.rows)
            s.mosh = m
            m.onFrame = { st ->
                s.lastActivity = System.currentTimeMillis()
                s.emulator.copyFrom(st)
                s.onScreenUpdate()
            }
            m.onClosed = { reason -> if (reason.contains("ended on the server")) s.userClosed = true; scope.launch { disconnect(s, reason) } }
            s.writer = { data -> m.sendKeys(data) }
            s.resizer = { cols, rows -> m.resize(cols, rows) }
            s.closer = { Thread { m.close() }.start() }
            m.start()
            onConnected(s, "Mosh session opened to ${c.host} (UDP ${info.port})")
            s.note.value = null
            // Contact indicator, like mosh's "Last contact" banner.
            scope.launch {
                while (s.mosh === m && m.closedReason == null) {
                    delay(1000)
                    val silent = (System.currentTimeMillis() - m.lastHeardAt) / 1000
                    s.note.value = if (m.lastHeardAt == 0L || m.isStale()) {
                        if (!network.online.value) "Offline — Mosh will resume when the network returns"
                        else "No contact with server for ${silent}s — waiting (Mosh keeps the session)"
                    } else null
                }
            }
        } catch (e: Exception) {
            s.note.value = null
            if (e is NeedsPasswordException) { s.state.value = SshState.Failed("PASSWORD_REQUIRED"); return }
            onConnectFailed(s, e)
        }
    }

    /** Runs [command] and collects stdout+stderr until [done] matches, the command exits, or the timeout elapses. */
    fun execUntil(client: SSHClient, command: String, timeoutSec: Int, done: (String) -> Boolean): Pair<String, Int?> {
        client.startSession().use { session ->
            val cmd: Command = session.exec(command)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(4096)
            val end = System.currentTimeMillis() + timeoutSec * 1000L
            while (System.currentTimeMillis() < end) {
                var read = false
                if (cmd.inputStream.available() > 0) { val n = cmd.inputStream.read(buf); if (n > 0) { out.write(buf, 0, n); read = true } }
                if (cmd.errorStream.available() > 0) { val n = cmd.errorStream.read(buf); if (n > 0) { out.write(buf, 0, n); read = true } }
                if (done(out.toString())) return out.toString() to null
                if (!read) { if (!cmd.isOpen && cmd.inputStream.available() == 0 && cmd.errorStream.available() == 0) break; Thread.sleep(50) }
            }
            try { cmd.join(2, TimeUnit.SECONDS) } catch (_: Exception) {}
            return out.toString() to cmd.exitStatus
        }
    }

    private fun maybeAutoReconnect(s: SshSession) {
        val c = s.connection
        val enabled = settings.value.autoReconnect || ConnExtras.of(c).autoReconnect
        if (!enabled || s.userClosed || _sessions.value.none { it.id == s.id }) return
        if (s.state.value is SshState.Failed && (s.state.value as SshState.Failed).message.let { it == "PASSWORD_REQUIRED" || it == "Authentication failed" || it == "Host key rejected" }) return
        if (s.reconnectAttempts >= settings.value.reconnectAttempts) { s.note.value = "Auto-reconnect stopped after ${s.reconnectAttempts} attempts"; return }
        s.reconnectAttempts++
        val wait = minOf(60_000L, 2000L shl (s.reconnectAttempts - 1))
        scope.launch {
            if (!network.online.value) s.note.value = "Offline — will reconnect when the network returns"
            network.online.first { it }
            var left = wait / 1000
            while (left > 0 && !s.userClosed) { s.note.value = "Reconnecting in ${left}s (attempt ${s.reconnectAttempts}/${settings.value.reconnectAttempts})…"; delay(1000); left-- }
            if (!s.userClosed && s.state.value !is SshState.Connected && s.state.value !is SshState.Connecting && _sessions.value.any { it.id == s.id }) reconnect(s)
        }
    }

    private suspend fun connectInteractive(s: SshSession, oneTimePassword: String?) {
        val c = s.connection
        try {
            val client = connectClient(c, oneTimePassword)
            val session = client.startSession()
            session.allocatePTY("xterm-256color", s.emulator.cols, s.emulator.rows, 0, 0, emptyMap())
            val shell = session.startShell()
            s.client = client; s.session = session; s.shell = shell
            val out = shell.outputStream
            s.output = out
            s.writer = { data ->
                scope.launch {
                    try { synchronized(out) { out.write(data); out.flush() } } catch (e: Exception) { disconnect(s, e.message ?: "write failed") }
                }
            }
            s.resizer = { cols, rows -> scope.launch { try { shell.changeWindowDimensions(cols, rows, 0, 0) } catch (_: Exception) {} } }
            s.closer = { try { client.disconnect() } catch (_: Exception) {} }
            onConnected(s, "SSH session opened to ${c.username}@${c.host}:${c.port}")
            try { onSshConnected(c, s.oneTimePassword) } catch (_: Exception) {}
            s.readJob = scope.launch {
                val input = shell.inputStream
                val buf = ByteArray(16384)
                try {
                    while (isActive) {
                        val n = input.read(buf)
                        if (n < 0) break
                        s.lastActivity = System.currentTimeMillis()
                        s.emulator.append(buf, n)
                        if (c.loggingEnabled && s.log.length < MAX_LOG) synchronized(s.log) { s.log.append(stripAnsi(String(buf, 0, n, Charsets.UTF_8))) }
                        s.onScreenUpdate()
                    }
                    s.userClosed = true // normal end (e.g. `exit`): no alert, no auto-reconnect
                    disconnect(s, "Remote host closed the connection")
                } catch (e: Exception) {
                    disconnect(s, e.message ?: "Connection lost")
                }
            }
        } catch (e: NeedsPasswordException) {
            s.state.value = SshState.Failed("PASSWORD_REQUIRED")
        } catch (e: Exception) {
            onConnectFailed(s, e)
        }
    }

    fun reconnect(s: SshSession, oneTimePassword: String? = null) {
        cleanup(s)
        s.emulator.append("\r\n\u001b[36m— reconnecting —\u001b[0m\r\n".toByteArray())
        s.state.value = SshState.Connecting
        s.onScreenUpdate()
        // Give the OS a moment to release the previous socket and settle the routing table before the next attempt.
        // Without this, a fast click on Reconnect right after a VPN-induced drop often trips
        // "Permission denied: getsockopt" on Windows because the new socket setup races the old one's teardown.
        scope.launch {
            delay(400)
            if (!s.userClosed) open(s.connection, oneTimePassword, s)
        }
    }

    private fun cleanup(s: SshSession) {
        val closer = s.closer
        s.closer = {}
        try { closer() } catch (_: Exception) {}
        s.mosh = null; s.telnet = null
        s.readJob?.cancel()
        try { s.shell?.close() } catch (_: Exception) {}
        try { s.session?.close() } catch (_: Exception) {}
        try { s.client?.disconnect() } catch (_: Exception) {}
        s.shell = null; s.session = null; s.client = null; s.output = null
        s.writer = {}; s.resizer = { _, _ -> }
    }

    fun disconnect(s: SshSession, reason: String = "Disconnected") {
        if (s.state.value !is SshState.Connected) { cleanup(s); return }
        s.state.value = SshState.Disconnected(reason)
        cleanup(s)
        s.emulator.append("\r\n\u001b[33m[$reason]\u001b[0m\r\n".toByteArray())
        s.onScreenUpdate()
        val c = s.connection
        activity.log(if (c.type == ConnType.SSH) ActivityType.SSH_DISCONNECT else ActivityType.REMOTE_DISCONNECT,
            "${ConnType.label(c.type)} session to ${c.host} ended: $reason (duration ${(System.currentTimeMillis() - s.startedAt) / 1000}s)",
            folderId = c.folderId, connectionId = c.id, connectionType = c.type, server = c.name)
        scope.launch { saveLog(s) }
        if (!s.userClosed) {
            if (settings.value.interruptionAlerts) Alerts.post(context, "Connection interrupted", "${c.name} (${ConnType.label(c.type)}): $reason")
            maybeAutoReconnect(s)
        }
    }

    /** Closes and removes a session tab. */
    fun close(s: SshSession) {
        s.userClosed = true
        disconnect(s, "Closed by user")
        _sessions.update { list -> list.filterNot { it.id == s.id } }
        SessionService.refresh(context)
    }

    private suspend fun saveLog(s: SshSession) {
        val text = synchronized(s.log) { s.log.toString().also { s.log.setLength(0) } }
        if (text.isBlank()) return
        val c = s.connection
        val header = "# SysAdmin Mobile Pro session log\n# ${c.name} (${c.username}@${c.host}:${c.port})\n# Started ${Fmt.dateTimeSec(s.startedAt)}\n\n"
        val f = File(files.logsDir(c.folderId), "${AppFiles.safeName(c.name)}_${AppFiles.stamp()}.log.enc")
        val bytes = (header + text).toByteArray()
        f.writeBytes(crypto.encryptStorage(bytes))
        db.terminalLogs().insert(TerminalLogEntity(folderId = c.folderId, connectionId = c.id, connectionName = c.name,
            filePath = f.absolutePath, startedAt = s.startedAt, endedAt = System.currentTimeMillis(), sizeBytes = bytes.size.toLong()))
    }

    /** Decrypts a stored terminal log into the share cache for export. */
    fun exportLog(entity: TerminalLogEntity): File {
        val src = File(entity.filePath)
        val out = File(files.shareDir(), src.name.removeSuffix(".enc"))
        out.writeBytes(crypto.decryptStorage(src.readBytes()))
        return out
    }

    fun recordCommand(connectionId: Long, cmd: String) {
        if (cmd.length > 500) return
        scope.launch { db.commandHistory().insert(CommandHistoryEntity(connectionId = connectionId, command = cmd)) }
    }

    suspend fun history(connectionId: Long) = db.commandHistory().recent(connectionId).map { it.command }.distinct()

    /** Runs non-interactive commands on an existing authenticated client. */
    fun exec(client: SSHClient, command: String, timeoutSec: Long = 30): ExecResult {
        client.startSession().use { session ->
            val cmd = session.exec(command)
            val out = cmd.inputStream.readBytes().toString(Charsets.UTF_8)
            val err = cmd.errorStream.readBytes().toString(Charsets.UTF_8)
            cmd.join(timeoutSec, TimeUnit.SECONDS)
            return ExecResult(command, out, err, cmd.exitStatus)
        }
    }

    companion object {
        private const val MAX_LOG = 4 * 1024 * 1024
        private const val TELNET_WARNING = "\u001b[33m⚠ Telnet is unencrypted: passwords and data are sent in clear text. Prefer SSH where possible.\u001b[0m\r\n"
        private val ANSI = Regex("\u001B\\[[0-?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)?|\u001B[()*+][0-9A-Za-z]|\u001B[=>78DEHMc]|\r")
        fun stripAnsi(s: String) = s.replace(ANSI, "")

        fun fingerprint(key: PublicKey): String {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            val digest = MessageDigest.getInstance("SHA-256").digest(blob)
            return "SHA256:" + java.util.Base64.getEncoder().withoutPadding().encodeToString(digest)
        }

        fun friendly(e: Throwable): String {
            val m = e.message ?: e.javaClass.simpleName
            return when {
                e is java.net.UnknownHostException -> "Unknown host"
                e is java.net.ConnectException -> "Connection refused or unreachable"
                e is java.net.SocketTimeoutException -> "Connection timed out"
                m.contains("Exhausted available authentication methods", true) -> "Authentication failed"
                m.contains("HOST_KEY_NOT_VERIFIABLE", true) || m.contains("Could not verify", true) -> "Host key rejected"
                // VPN / network interruption messages — rephrase so the user knows this is not a bug in their setup.
                m.contains("established connection was aborted", true) ||
                    m.contains("existing connection was forcibly closed", true) ||
                    m.contains("Connection reset", true) ->
                    "Connection dropped — likely a VPN or network change. Click Reconnect."
                // Windows VPN transient socket errors when setting socket options.
                m.contains("Permission denied: getsockopt", true) || m.contains("getsockopt: EACCES", true) ->
                    "Network changed during connection — try Reconnect again."
                m.contains("NoRouteToHost", true) -> "No route to host (check VPN or network)"
                else -> m
            }
        }

        /** True when the exception looks like a transient Windows socket glitch caused by a VPN or routing change. */
        fun isTransientSocketGlitch(e: Throwable): Boolean {
            val m = e.message ?: return false
            return m.contains("getsockopt", true) ||
                m.contains("Connection reset", true) ||
                m.contains("established connection was aborted", true) ||
                m.contains("existing connection was forcibly closed", true)
        }
    }
}
