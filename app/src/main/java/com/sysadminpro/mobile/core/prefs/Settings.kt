package com.sysadminpro.mobile.core.prefs

import kotlinx.serialization.Serializable

@Serializable
data class Settings(
    val theme: String = "dark", // dark | light | system
    val appLock: Boolean = false,
    val vaultAutoLockMin: Int = 5,
    val lockOnBackground: Boolean = true,
    val sessionTimeoutMin: Int = 0, // 0 = never
    val gatewayHost: String = "",
    val gatewayPort: Int = 4822,
    val gatewayTls: Boolean = false,
    val termFontSize: Int = 14,
    val termTheme: String = "midnight",
    val scrollback: Int = 3000,
    val companyName: String = "",
    val reportAuthor: String = "",
    val logoPath: String = "",
    val pingCount: Int = 10,
    val pingInterval: Double = 1.0,
    val statusCheckEnabled: Boolean = true,
    val maxPortsPerAudit: Int = 1024,
    val auditConcurrency: Int = 16,
    val auditCooldownSec: Int = 60,
    val dnsServer: String = "",
    // Power & connection management
    val keepScreenOn: Boolean = true,
    val keepConnectionsAlive: Boolean = true,
    val transferNotifications: Boolean = true,
    val autoReconnect: Boolean = false,
    val reconnectAttempts: Int = 5,
    val vncClipboardSync: Boolean = true,
    val interruptionAlerts: Boolean = true,
)

