package com.sysadminpro.mobile.feature.rdp

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.session.SessionService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class RdpState {
    data object Loading : RdpState()
    data object Connecting : RdpState()
    data object Connected : RdpState()
    data class Disconnected(val reason: String) : RdpState()
    data class Failed(val message: String) : RdpState()
}

class RdpSession(val id: String, val connection: ConnectionEntity) {
    val state = MutableStateFlow<RdpState>(RdpState.Loading)
    var webView: WebView? = null
    var tunnel: GuacdTunnel? = null
    var password: String = ""
    val startedAt = System.currentTimeMillis()
    var mode = "touchpad"
}

class RdpNeedsPasswordException : Exception("Password required")

@Singleton
class RdpManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val vault: VaultRepository,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val _sessions = MutableStateFlow<List<RdpSession>>(emptyList())
    val sessions: StateFlow<List<RdpSession>> = _sessions.asStateFlow()

    init { SessionService.providers.add { _sessions.value.size } }

    fun get(id: String) = _sessions.value.firstOrNull { it.id == id }

    fun gatewayFor(c: ConnectionEntity): Triple<String, Int, Boolean> {
        val s = settings.value
        return if (c.gatewayHost.isNotBlank()) Triple(c.gatewayHost, c.gatewayPort, c.gatewayTls)
        else Triple(s.gatewayHost, s.gatewayPort, s.gatewayTls)
    }

    /** Resolves credentials; throws [RdpNeedsPasswordException] when a one-time password must be entered. */
    suspend fun open(c: ConnectionEntity, oneTimePassword: String? = null): RdpSession {
        val (gw, _, _) = gatewayFor(c)
        if (gw.isBlank()) throw IllegalStateException("No RDP gateway configured. Set the guacd gateway in Settings → RDP gateway.")
        val secret = c.credentialId?.let { vault.reveal(it, c.folderId) }
        val pw = oneTimePassword ?: secret?.secret ?: throw RdpNeedsPasswordException()
        val s = RdpSession(UUID.randomUUID().toString(), if (c.username.isBlank() && secret != null) c.copy(username = secret.username) else c)
        s.password = pw
        _sessions.update { it + s }
        main.post { createWebView(s); SessionService.refresh(context) }
        return s
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface", "AddJavascriptInterface")
    private fun createWebView(s: RdpSession) {
        val wv = WebView(context)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = false
        wv.settings.allowFileAccess = false
        wv.settings.allowContentAccess = false
        wv.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        wv.webViewClient = object : WebViewClient() {
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true
        }
        wv.addJavascriptInterface(Bridge(s), "AndroidRdp")
        wv.loadUrl("file:///android_asset/rdp/index.html")
        s.webView = wv
    }

    private fun js(s: RdpSession, code: String) { main.post { s.webView?.evaluateJavascript(code, null) } }

    inner class Bridge(private val s: RdpSession) {
        @JavascriptInterface fun send(instruction: String) {
            val t = s.tunnel ?: return
            scope.launch { try { t.sendRaw(instruction) } catch (e: Exception) { end(s, e.message ?: "Connection lost") } }
        }
        @JavascriptInterface fun ready(width: Int, height: Int, dpi: Int) { start(s, width, height, dpi) }
        @JavascriptInterface fun autoSize(): Boolean = s.connection.rdpWidth <= 0
        @JavascriptInterface fun clipboard(text: String) {
            main.post {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Remote clipboard", text))
            }
        }
        @JavascriptInterface fun state(st: String) { if (st == "3") s.state.value = RdpState.Connected }
        @JavascriptInterface fun error(msg: String) { end(s, msg, failed = true) }
        @JavascriptInterface fun disconnect() { end(s, "Disconnected") }
        @JavascriptInterface fun log(msg: String) { android.util.Log.d("RDP", msg) }
    }

    private fun start(s: RdpSession, w: Int, h: Int, dpi: Int) {
        val c = s.connection
        val (gw, port, tls) = gatewayFor(c)
        s.state.value = RdpState.Connecting
        scope.launch {
            val tunnel = GuacdTunnel(gw, port, tls)
            try {
                val width = if (c.rdpWidth > 0) c.rdpWidth else w
                val height = if (c.rdpHeight > 0) c.rdpHeight else h
                tunnel.connect(GuacdTunnel.Params(Fmt.cleanHost(c.host), c.port, c.username, s.password, c.domain,
                    c.rdpSecurity, c.rdpIgnoreCert, width, height, if (c.rdpWidth > 0) 96 else dpi, c.rdpColorDepth))
                s.password = ""
                s.tunnel = tunnel
                s.state.value = RdpState.Connected
                db.connections().markConnected(c.id, System.currentTimeMillis())
                db.connections().updateStatus(c.id, "ONLINE", System.currentTimeMillis(), null)
                activity.log(ActivityType.RDP_CONNECT, "RDP session opened to ${c.host}:${c.port} via gateway $gw",
                    folderId = c.folderId, connectionId = c.id, connectionType = ConnType.RDP, server = c.name)
                tunnel.pump { chunk -> js(s, "guacReceive(" + JSONObject.quote(chunk) + ")") }
                end(s, "Remote session ended")
            } catch (e: Exception) {
                tunnel.close()
                val msg = e.message ?: "RDP connection failed"
                if (s.state.value is RdpState.Connected) end(s, msg) else {
                    s.state.value = RdpState.Failed(msg)
                    js(s, "guacClosed(" + JSONObject.quote(msg) + ")")
                    activity.log(ActivityType.CONNECTION_FAILURE, "RDP to ${c.host}:${c.port} failed: $msg", status = "FAILURE",
                        folderId = c.folderId, connectionId = c.id, connectionType = ConnType.RDP, server = c.name)
                }
            }
        }
    }

    private fun end(s: RdpSession, reason: String, failed: Boolean = false) {
        val wasConnected = s.state.value is RdpState.Connected
        if (s.state.value is RdpState.Disconnected) return
        s.tunnel?.close(); s.tunnel = null
        s.state.value = if (failed && !wasConnected) RdpState.Failed(reason) else RdpState.Disconnected(reason)
        js(s, "guacClosed(" + JSONObject.quote(reason) + ")")
        if (wasConnected) {
            val c = s.connection
            activity.log(ActivityType.RDP_DISCONNECT, "RDP session to ${c.host} ended: $reason (duration ${(System.currentTimeMillis() - s.startedAt) / 1000}s)",
                folderId = c.folderId, connectionId = c.id, connectionType = ConnType.RDP, server = c.name)
        }
    }

    fun sendKeys(s: RdpSession, keysyms: List<Int>) = js(s, "sendKeys([" + keysyms.joinToString(",") + "])")
    fun showKeyboard(s: RdpSession) = js(s, "showKeyboard()")
    fun setMode(s: RdpSession, mode: String) { s.mode = mode; js(s, "setMode(" + JSONObject.quote(mode) + ")") }
    fun pasteToRemote(s: RdpSession, text: String) = js(s, "sendClipboard(" + JSONObject.quote(text) + ")")

    fun close(s: RdpSession) {
        end(s, "Closed by user")
        main.post {
            s.webView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it); it.destroy() }
            s.webView = null
        }
        _sessions.update { list -> list.filterNot { it.id == s.id } }
        SessionService.refresh(context)
    }

    suspend fun reconnect(s: RdpSession, oneTimePassword: String? = null): RdpSession {
        close(s)
        val fresh = db.connections().get(s.connection.id) ?: s.connection
        return open(fresh, oneTimePassword)
    }

    companion object {
        const val KEY_CTRL = 0xFFE3; const val KEY_ALT = 0xFFE9; const val KEY_SHIFT = 0xFFE1
        const val KEY_DEL = 0xFFFF; const val KEY_SUPER = 0xFFEB; const val KEY_ESC = 0xFF1B
        const val KEY_TAB = 0xFF09; const val KEY_ENTER = 0xFF0D; const val KEY_BACKSPACE = 0xFF08
        const val KEY_F4 = 0xFFC1; const val KEY_PRINT = 0xFF61
        const val KEY_LEFT = 0xFF51; const val KEY_UP = 0xFF52; const val KEY_RIGHT = 0xFF53; const val KEY_DOWN = 0xFF54
    }
}
