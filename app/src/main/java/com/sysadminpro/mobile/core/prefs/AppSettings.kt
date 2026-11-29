package com.sysadminpro.mobile.core.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppSettings(context: Context) {
    private val sp = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val value: Settings get() = _state.value

    private fun load() = Settings(
        theme = sp.getString("theme", "dark")!!,
        appLock = sp.getBoolean("appLock", false),
        vaultAutoLockMin = sp.getInt("vaultAutoLockMin", 5),
        lockOnBackground = sp.getBoolean("lockOnBackground", true),
        sessionTimeoutMin = sp.getInt("sessionTimeoutMin", 0),
        gatewayHost = sp.getString("gatewayHost", "")!!,
        gatewayPort = sp.getInt("gatewayPort", 4822),
        gatewayTls = sp.getBoolean("gatewayTls", false),
        termFontSize = sp.getInt("termFontSize", 14),
        termTheme = sp.getString("termTheme", "midnight")!!,
        scrollback = sp.getInt("scrollback", 3000),
        companyName = sp.getString("companyName", "")!!,
        reportAuthor = sp.getString("reportAuthor", "")!!,
        logoPath = sp.getString("logoPath", "")!!,
        pingCount = sp.getInt("pingCount", 10),
        pingInterval = sp.getFloat("pingInterval", 1f).toDouble(),
        statusCheckEnabled = sp.getBoolean("statusCheckEnabled", true),
        maxPortsPerAudit = sp.getInt("maxPortsPerAudit", 1024),
        auditConcurrency = sp.getInt("auditConcurrency", 16),
        auditCooldownSec = sp.getInt("auditCooldownSec", 60),
        dnsServer = sp.getString("dnsServer", "")!!,
        keepScreenOn = sp.getBoolean("keepScreenOn", true),
        keepConnectionsAlive = sp.getBoolean("keepConnectionsAlive", true),
        transferNotifications = sp.getBoolean("transferNotifications", true),
        autoReconnect = sp.getBoolean("autoReconnect", false),
        reconnectAttempts = sp.getInt("reconnectAttempts", 5),
        vncClipboardSync = sp.getBoolean("vncClipboardSync", true),
        interruptionAlerts = sp.getBoolean("interruptionAlerts", true),
    )

    fun update(block: (Settings) -> Settings) {
        val s = block(_state.value)
        sp.edit()
            .putString("theme", s.theme).putBoolean("appLock", s.appLock)
            .putInt("vaultAutoLockMin", s.vaultAutoLockMin).putBoolean("lockOnBackground", s.lockOnBackground)
            .putInt("sessionTimeoutMin", s.sessionTimeoutMin)
            .putString("gatewayHost", s.gatewayHost).putInt("gatewayPort", s.gatewayPort).putBoolean("gatewayTls", s.gatewayTls)
            .putInt("termFontSize", s.termFontSize).putString("termTheme", s.termTheme).putInt("scrollback", s.scrollback)
            .putString("companyName", s.companyName).putString("reportAuthor", s.reportAuthor).putString("logoPath", s.logoPath)
            .putInt("pingCount", s.pingCount).putFloat("pingInterval", s.pingInterval.toFloat())
            .putBoolean("statusCheckEnabled", s.statusCheckEnabled)
            .putInt("maxPortsPerAudit", s.maxPortsPerAudit).putInt("auditConcurrency", s.auditConcurrency)
            .putInt("auditCooldownSec", s.auditCooldownSec).putString("dnsServer", s.dnsServer)
            .putBoolean("keepScreenOn", s.keepScreenOn).putBoolean("keepConnectionsAlive", s.keepConnectionsAlive)
            .putBoolean("transferNotifications", s.transferNotifications).putBoolean("autoReconnect", s.autoReconnect)
            .putInt("reconnectAttempts", s.reconnectAttempts).putBoolean("vncClipboardSync", s.vncClipboardSync)
            .putBoolean("interruptionAlerts", s.interruptionAlerts)
            .apply()
        _state.value = s
    }
}
