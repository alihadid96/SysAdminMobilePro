package com.sysadminpro.mobile.feature.tunnels

import android.content.Context
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.TunnelRule
import com.sysadminpro.mobile.core.net.Alerts
import com.sysadminpro.mobile.core.net.NetworkMonitor
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.feature.session.SessionService
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.proto.net.ProxyStream
import com.sysadminpro.mobile.proto.net.Socks5Server
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.forwarded.RemotePortForwarder
import net.schmizz.sshj.connection.channel.forwarded.SocketForwardingConnectListener
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import javax.inject.Inject
import javax.inject.Singleton

enum class TunnelStatus { STOPPED, STARTING, ACTIVE, FAILED, RECONNECTING }

data class TunnelState(val status: TunnelStatus, val message: String = "", val connections: Int = 0)

/** Running forwarding rules for one SSH profile, sharing a dedicated SSH connection. */
class TunnelGroup(val connection: ConnectionEntity) {
    var client: SSHClient? = null
    val states = MutableStateFlow<Map<String, TunnelState>>(emptyMap())
    internal val closers = HashMap<String, () -> Unit>()
    internal val running = HashSet<String>()
    internal var monitor: Job? = null
    internal var password: String? = null
    internal var attempts = 0
    fun set(id: String, st: TunnelState) = states.update { it + (id to st) }
}

/**
 * SSH port forwarding: local (-L), remote (-R) and dynamic SOCKS5 (-D).
 * Rules are stored on the SSH profile; tunnels survive screen changes and reconnect after SSH drops when enabled.
 */
@Singleton
class TunnelManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val ssh: SshManager,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
    private val network: NetworkMonitor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _groups = MutableStateFlow<Map<Long, TunnelGroup>>(emptyMap())
    val groups: StateFlow<Map<Long, TunnelGroup>> = _groups.asStateFlow()

    init {
        SessionService.providers.add { _groups.value.values.sumOf { it.running.size } }
        ssh.onSshConnected = { c, pw ->
            val auto = ConnExtras.of(c).tunnels.filter { it.autoStart }
            if (auto.isNotEmpty()) start(c, auto, pw)
        }
    }

    fun activeCount() = _groups.value.values.sumOf { it.running.size }

    fun group(connId: Long): TunnelGroup? = _groups.value[connId]

    suspend fun saveRules(c: ConnectionEntity, rules: List<TunnelRule>) {
        val fresh = db.connections().get(c.id) ?: c
        db.connections().update(fresh.copy(extraJson = ConnExtras.encode(ConnExtras.of(fresh).copy(tunnels = rules))))
    }

    /** Starts [rules] (all enabled rules if null). [password] is used when the profile prompts for one. */
    fun start(c: ConnectionEntity, rules: List<TunnelRule>, password: String? = null, onError: (String) -> Unit = {}) {
        scope.launch {
            mutex.withLock {
                val g = _groups.value[c.id] ?: TunnelGroup(c).also { ng -> _groups.update { it + (c.id to ng) } }
                if (password != null) g.password = password
                rules.forEach { g.set(it.id, TunnelState(TunnelStatus.STARTING, "Connecting…")) }
                try {
                    val client = ensureClient(g)
                    rules.forEach { r -> if (r.id !in g.running) startRule(g, client, r) }
                } catch (e: Exception) {
                    val msg = SshManager.friendly(e)
                    rules.forEach { g.set(it.id, TunnelState(TunnelStatus.FAILED, msg)) }
                    onError(if (e is com.sysadminpro.mobile.feature.ssh.NeedsPasswordException) "PASSWORD_REQUIRED" else msg)
                }
                SessionService.refresh(context)
            }
        }
    }

    private suspend fun ensureClient(g: TunnelGroup): SSHClient {
        g.client?.let { if (it.isConnected && it.isAuthenticated) return it }
        val client = ssh.connectClient(g.connection, g.password)
        g.client = client
        g.attempts = 0
        g.monitor?.cancel()
        g.monitor = scope.launch { watch(g, client) }
        return client
    }

    private fun startRule(g: TunnelGroup, client: SSHClient, r: TunnelRule) {
        try {
            when (r.type) {
                TunnelRule.LOCAL -> {
                    val ss = ServerSocket()
                    ss.reuseAddress = true
                    ss.bind(InetSocketAddress(InetAddress.getByName(r.bindHost.ifBlank { "127.0.0.1" }), r.bindPort))
                    val fwd = client.newLocalPortForwarder(Parameters(r.bindHost, ss.localPort, r.destHost, r.destPort), ss)
                    Thread({ try { fwd.listen() } catch (_: Exception) {} }, "tunnel-L-${r.bindPort}").apply { isDaemon = true; start() }
                    g.closers[r.id] = { try { fwd.close() } catch (_: Exception) {}; try { ss.close() } catch (_: Exception) {} }
                }
                TunnelRule.REMOTE -> {
                    val fwd = try {
                        client.remotePortForwarder.bind(RemotePortForwarder.Forward(r.bindHost.ifBlank { "127.0.0.1" }, r.bindPort),
                            SocketForwardingConnectListener(InetSocketAddress(r.destHost, r.destPort)))
                    } catch (e: Exception) {
                        throw IllegalStateException("The server refused remote forwarding on ${r.bindHost}:${r.bindPort}. Check AllowTcpForwarding / " +
                            "GatewayPorts in sshd_config and that the port is free (${e.message}).")
                    }
                    g.closers[r.id] = { try { client.remotePortForwarder.cancel(fwd) } catch (_: Exception) {} }
                }
                else -> {
                    val socks = Socks5Server(r.bindHost.ifBlank { "127.0.0.1" }, r.bindPort) { host, port ->
                        val ch = client.newDirectConnection(host, port)
                        object : ProxyStream {
                            override val input: InputStream = ch.inputStream
                            override val output: OutputStream = ch.outputStream
                            override fun close() = ch.close()
                        }
                    }
                    socks.onError = { msg -> g.set(r.id, (g.states.value[r.id] ?: TunnelState(TunnelStatus.ACTIVE)).copy(message = msg)) }
                    socks.start()
                    g.closers[r.id] = { socks.stop() }
                }
            }
            g.running += r.id
            g.set(r.id, TunnelState(TunnelStatus.ACTIVE, r.describe()))
            activity.log(ActivityType.TUNNEL, "Tunnel started on ${g.connection.name}: ${r.describe()}", folderId = g.connection.folderId,
                connectionId = g.connection.id, connectionType = ConnType.SSH, server = g.connection.name)
        } catch (e: java.net.BindException) {
            g.set(r.id, TunnelState(TunnelStatus.FAILED, "Local port ${r.bindPort} is in use or not allowed (ports below 1024 need root)."))
        } catch (e: Exception) {
            g.set(r.id, TunnelState(TunnelStatus.FAILED, e.message ?: e.javaClass.simpleName))
        }
    }

    /** Detects SSH loss, marks rules, and (if enabled) reconnects and restarts the rules that were running. */
    private suspend fun watch(g: TunnelGroup, client: SSHClient) {
        while (scope.isActive) {
            delay(3000)
            if (g.client !== client) return
            if (client.isConnected) continue
            val wanted = g.running.toList()
            wanted.forEach { id -> g.closers.remove(id)?.invoke(); g.set(id, TunnelState(TunnelStatus.RECONNECTING, "SSH connection lost")) }
            g.running.clear(); g.client = null
            if (settings.value.interruptionAlerts) Alerts.post(context, "Tunnels interrupted", "${g.connection.name}: SSH connection lost")
            val auto = settings.value.autoReconnect || ConnExtras.of(g.connection).autoReconnect
            if (!auto) { wanted.forEach { g.set(it, TunnelState(TunnelStatus.FAILED, "SSH connection lost — tap start to reconnect")) }; SessionService.refresh(context); return }
            while (g.attempts < settings.value.reconnectAttempts) {
                g.attempts++
                network.online.first { it }
                delay(minOf(60_000L, 2000L shl (g.attempts - 1)))
                try {
                    val rules = ConnExtras.of(db.connections().get(g.connection.id) ?: g.connection).tunnels.filter { it.id in wanted }
                    mutex.withLock { val c = ensureClient(g); rules.forEach { startRule(g, c, it) } }
                    return
                } catch (e: Exception) {
                    wanted.forEach { g.set(it, TunnelState(TunnelStatus.RECONNECTING, "Retry ${g.attempts}/${settings.value.reconnectAttempts}: ${SshManager.friendly(e)}")) }
                }
            }
            wanted.forEach { g.set(it, TunnelState(TunnelStatus.FAILED, "Reconnect failed after ${g.attempts} attempts")) }
            return
        }
    }

    fun stop(connId: Long, ruleId: String) {
        val g = _groups.value[connId] ?: return
        g.closers.remove(ruleId)?.let { close -> scope.launch { close() } } // network I/O: never on the UI thread
        g.running -= ruleId
        g.set(ruleId, TunnelState(TunnelStatus.STOPPED))
        if (g.running.isEmpty()) disconnect(g)
        SessionService.refresh(context)
    }

    fun stopAll(connId: Long) {
        val g = _groups.value[connId] ?: return
        val closers = g.closers.values.toList(); g.closers.clear()
        scope.launch { closers.forEach { try { it() } catch (_: Exception) {} } }
        g.running.toList().forEach { g.set(it, TunnelState(TunnelStatus.STOPPED)) }
        g.running.clear()
        disconnect(g)
        SessionService.refresh(context)
    }

    private fun disconnect(g: TunnelGroup) {
        g.monitor?.cancel(); g.monitor = null
        val c = g.client; g.client = null
        scope.launch { try { c?.disconnect() } catch (_: Exception) {} }
    }
}
