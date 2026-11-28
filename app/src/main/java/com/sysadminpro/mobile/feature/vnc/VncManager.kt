package com.sysadminpro.mobile.feature.vnc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.net.Alerts
import com.sysadminpro.mobile.core.net.NetworkMonitor
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.session.SessionService
import com.sysadminpro.mobile.proto.vnc.RfbAuthException
import com.sysadminpro.mobile.proto.vnc.RfbClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class VncState {
    data object Connecting : VncState()
    data object Connected : VncState()
    data class Disconnected(val reason: String) : VncState()
    data class Failed(val message: String, val needsPassword: Boolean = false) : VncState()
}

/** Connection quality derived from frame latency (request → update) and throughput. */
data class VncQuality(val latencyMs: Long, val kbps: Long, val label: String)

class VncSession(val id: String, val connection: ConnectionEntity) {
    val state = MutableStateFlow<VncState>(VncState.Connecting)
    val quality = MutableStateFlow(VncQuality(0, 0, "—"))
    val size = MutableStateFlow(0 to 0)
    val note = MutableStateFlow<String?>(null)
    @Volatile var client: RfbClient? = null
    @Volatile var bitmap: Bitmap? = null
    var onFrame: () -> Unit = {}
    internal var password: String? = null
    @Volatile var userClosed = false
    var attempts = 0
    val startedAt = System.currentTimeMillis()
    private val lock = Any()

    /** Copies changed framebuffer pixels into the display bitmap. */
    fun blit(x: Int, y: Int, w: Int, h: Int) {
        val c = client ?: return
        synchronized(lock) {
            val bmp = bitmap ?: return
            if (bmp.width != c.width || bmp.height != c.height) return
            val px = c.pixels
            val cw = minOf(w, c.width - x); val ch = minOf(h, c.height - y)
            if (cw <= 0 || ch <= 0) return
            bmp.setPixels(px, y * c.width + x, c.width, x, y, cw, ch)
        }
    }

    fun ensureBitmap(w: Int, h: Int) {
        synchronized(lock) {
            if (bitmap?.width != w || bitmap?.height != h) bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
    }
}

class VncNeedsPasswordException : Exception("VNC password required")

@Singleton
class VncManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val vault: VaultRepository,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
    private val network: NetworkMonitor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _sessions = MutableStateFlow<List<VncSession>>(emptyList())
    val sessions: StateFlow<List<VncSession>> = _sessions.asStateFlow()

    init { SessionService.providers.add { _sessions.value.count { it.state.value is VncState.Connected || it.state.value is VncState.Connecting } } }

    fun get(id: String) = _sessions.value.firstOrNull { it.id == id }

    /** Starts a session; the password comes from the vault credential, a one-time prompt, or none. */
    suspend fun open(c: ConnectionEntity, oneTimePassword: String?): VncSession {
        val pw = oneTimePassword ?: c.credentialId?.let { vault.reveal(it, c.folderId)?.secret }
        val s = VncSession(UUID.randomUUID().toString(), c)
        s.password = pw
        _sessions.update { it + s }
        SessionService.refresh(context)
        scope.launch { connect(s) }
        return s
    }

    private suspend fun connect(s: VncSession) {
        val c = s.connection
        s.state.value = VncState.Connecting
        val client = RfbClient(Fmt.cleanHost(c.host), c.port)
        try {
            withContext(Dispatchers.IO) { client.connect(s.password, c.timeoutSec * 1000, ConnExtras.of(c).vncShared) }
        } catch (e: RfbAuthException) {
            s.state.value = VncState.Failed(e.message ?: "Authentication failed", needsPassword = true)
            activity.log(ActivityType.CONNECTION_FAILURE, "VNC to ${c.host}:${c.port} failed: ${e.message}", status = "FAILURE",
                folderId = c.folderId, connectionId = c.id, connectionType = ConnType.VNC, server = c.name)
            return
        } catch (e: Exception) {
            val msg = when (e) {
                is java.net.UnknownHostException -> "Unknown host"
                is java.net.ConnectException -> "Connection refused or unreachable"
                is java.net.SocketTimeoutException -> "Connection timed out"
                else -> e.message ?: e.javaClass.simpleName
            }
            s.state.value = VncState.Failed(msg)
            activity.log(ActivityType.CONNECTION_FAILURE, "VNC to ${c.host}:${c.port} failed: $msg", status = "FAILURE",
                folderId = c.folderId, connectionId = c.id, connectionType = ConnType.VNC, server = c.name)
            maybeReconnect(s)
            return
        }
        s.client = client
        s.ensureBitmap(client.width, client.height)
        s.size.value = client.width to client.height
        var lastBytes = 0L; var lastAt = System.currentTimeMillis()
        client.onResize = { w, h -> s.ensureBitmap(w, h); s.size.value = w to h }
        client.onUpdate = { x, y, w, h -> s.blit(x, y, w, h) }
        client.onFrameComplete = {
            val now = System.currentTimeMillis()
            if (now - lastAt >= 1000) {
                val kbps = (client.bytesReceived - lastBytes) * 8 / (now - lastAt)
                lastBytes = client.bytesReceived; lastAt = now
                val lat = client.lastFrameLatencyMs
                s.quality.value = VncQuality(lat, kbps, when { lat < 120 -> "Excellent"; lat < 300 -> "Good"; lat < 800 -> "Fair"; else -> "Poor" })
            }
            s.onFrame()
        }
        client.onClipboard = { text ->
            if (settings.value.vncClipboardSync && text.isNotEmpty()) scope.launch(Dispatchers.Main) {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("VNC", text))
            }
        }
        client.onClosed = { reason -> onLost(s, reason) }
        s.state.value = VncState.Connected
        s.attempts = 0; s.note.value = null
        db.connections().markConnected(c.id, System.currentTimeMillis())
        db.connections().updateStatus(c.id, "ONLINE", System.currentTimeMillis(), null)
        activity.log(ActivityType.REMOTE_CONNECT, "VNC session opened to ${c.host}:${c.port} (${client.desktopName}, RFB ${client.protocolVersion}, ${client.width}×${client.height})",
            folderId = c.folderId, connectionId = c.id, connectionType = ConnType.VNC, server = c.name)
        // Watchdog: a silent server (e.g. network switched) is detected by missing updates despite pending requests.
        scope.launch {
            while (s.client === client && client.isOpen()) {
                delay(5000)
                if (System.currentTimeMillis() - client.lastUpdateMs > 30_000) client.requestUpdate(true)
            }
        }
        Thread({ client.run() }, "vnc-rx").apply { isDaemon = true; start() }
    }

    private fun onLost(s: VncSession, reason: String) {
        if (s.state.value !is VncState.Connected) return
        s.state.value = VncState.Disconnected(reason)
        val c = s.connection
        activity.log(ActivityType.REMOTE_DISCONNECT, "VNC session to ${c.host} ended: $reason (duration ${(System.currentTimeMillis() - s.startedAt) / 1000}s)",
            folderId = c.folderId, connectionId = c.id, connectionType = ConnType.VNC, server = c.name)
        if (!s.userClosed) {
            if (settings.value.interruptionAlerts) Alerts.post(context, "VNC connection lost", "${c.name}: $reason")
            maybeReconnect(s)
        }
        SessionService.refresh(context)
    }

    private fun maybeReconnect(s: VncSession) {
        val enabled = settings.value.autoReconnect || ConnExtras.of(s.connection).autoReconnect
        if (!enabled || s.userClosed || s.attempts >= settings.value.reconnectAttempts) return
        s.attempts++
        val wait = minOf(60_000L, 2000L shl (s.attempts - 1))
        scope.launch {
            network.online.first { it }
            var left = wait / 1000
            while (left > 0 && !s.userClosed) { s.note.value = "Reconnecting in ${left}s (attempt ${s.attempts})…"; delay(1000); left-- }
            if (!s.userClosed && _sessions.value.any { it.id == s.id }) connect(s)
        }
    }

    fun reconnect(s: VncSession, password: String? = null) {
        if (password != null) s.password = password
        s.userClosed = false
        try { s.client?.close("Reconnecting") } catch (_: Exception) {}
        s.client = null
        scope.launch { connect(s) }
    }

    fun close(s: VncSession) {
        s.userClosed = true
        s.client?.close("Closed by user")
        s.client = null
        _sessions.update { list -> list.filterNot { it.id == s.id } }
        SessionService.refresh(context)
    }
}
