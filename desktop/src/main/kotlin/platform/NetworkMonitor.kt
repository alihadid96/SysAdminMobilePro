package com.sysadminpro.mobile.core.net

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.awt.SystemTray
import java.awt.TrayIcon
import java.net.NetworkInterface

/** Watches the PC's network interfaces; emits when the active addresses change (e.g. Wi-Fi ↔ Ethernet ↔ VPN). */
class NetworkMonitor {
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online.asStateFlow()
    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val changes: SharedFlow<String> = _changes
    private var last: Set<String> = emptySet()

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            last = snapshot().keys
            _online.value = last.isNotEmpty()
            while (true) {
                delay(4000)
                val now = snapshot()
                val on = now.isNotEmpty()
                if (on != _online.value) _online.value = on
                if (now.keys != last) {
                    last = now.keys
                    _changes.tryEmit(if (on) describe() else "offline")
                }
            }
        }
    }

    private fun snapshot(): Map<String, String> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { ni -> ni.inetAddresses.toList().filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }.map { (it.hostAddress ?: "") to ni.displayName } }
            .toMap()
    } catch (_: Exception) { emptyMap() }

    fun describe(): String = snapshot().values.firstOrNull() ?: "offline"
}

/** Windows notifications (system tray balloons / toasts) for interrupted sessions and finished transfers. */
object Alerts {
    @Volatile var tray: TrayIcon? = null
    /** Set by the UI: true while the main window is focused. */
    @Volatile var windowFocused: () -> Boolean = { true }

    fun post(context: Context, title: String, text: String, onlyInBackground: Boolean = true) {
        if (onlyInBackground && windowFocused()) return
        val t = tray ?: return
        if (!SystemTray.isSupported()) return
        try { t.displayMessage(title, text, TrayIcon.MessageType.INFO) } catch (_: Exception) {}
    }
}
