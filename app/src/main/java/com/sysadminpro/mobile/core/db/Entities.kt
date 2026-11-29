package com.sysadminpro.mobile.core.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

object ConnType {
    const val SSH = "SSH"; const val RDP = "RDP"; const val MOSH = "MOSH"; const val TELNET = "TELNET"; const val VNC = "VNC"
    val ALL = listOf(SSH, MOSH, TELNET, RDP, VNC)
    /** Profile types stored in other_profiles.json in backups (added after v1). */
    val EXTRA = listOf(MOSH, TELNET, VNC)
    /** Types that open in the terminal. */
    val SHELL = listOf(SSH, MOSH, TELNET)
    /** Remote desktop types. */
    val DESKTOP = listOf(RDP, VNC)
    fun defaultPort(t: String) = when (t) { RDP -> 3389; TELNET -> 23; VNC -> 5900; else -> 22 }
    fun label(t: String) = when (t) { MOSH -> "Mosh"; TELNET -> "Telnet"; else -> t }
}
object AuthType { const val PASSWORD = "PASSWORD"; const val KEY = "KEY"; const val NONE = "NONE" }
object Severity {
    const val CRITICAL = "CRITICAL"; const val HIGH = "HIGH"; const val MEDIUM = "MEDIUM"
    const val LOW = "LOW"; const val INFO = "INFO"
    val ALL = listOf(CRITICAL, HIGH, MEDIUM, LOW, INFO)
    fun fromCvss(score: Double?): String = when {
        score == null -> INFO
        score >= 9.0 -> CRITICAL
        score >= 7.0 -> HIGH
        score >= 4.0 -> MEDIUM
        score > 0.0 -> LOW
        else -> INFO
    }
    fun rank(s: String) = when (s) { CRITICAL -> 0; HIGH -> 1; MEDIUM -> 2; LOW -> 3; else -> 4 }
}
object FindingStatus {
    const val OPEN = "OPEN"; const val IN_PROGRESS = "IN_PROGRESS"; const val RESOLVED = "RESOLVED"; const val ACCEPTED = "ACCEPTED"
    val ALL = listOf(OPEN, IN_PROGRESS, RESOLVED, ACCEPTED)
}

@Serializable
@Entity(tableName = "folders", indices = [Index("parentId")])
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val parentId: Long? = null,
    val name: String,
    val description: String = "",
    val color: Long = 0xFF22D3EE,
    val tags: String = "",
    val favorite: Boolean = false,
    val isDemo: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "connections", indices = [Index("folderId")])
data class ConnectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long,
    val type: String,
    val name: String,
    val host: String,
    val port: Int,
    val username: String = "",
    val authType: String = AuthType.PASSWORD,
    val credentialId: Long? = null,
    val tags: String = "",
    val notes: String = "",
    val favorite: Boolean = false,
    val os: String = "",
    val environment: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val lastConnectedAt: Long? = null,
    val lastStatus: String = "UNKNOWN",
    val lastCheckedAt: Long? = null,
    val lastLatencyMs: Long? = null,
    // SSH options
    val timeoutSec: Int = 15,
    val keepAliveSec: Int = 30,
    val termFontSize: Int = 14,
    val termTheme: String = "midnight",
    val loggingEnabled: Boolean = true,
    // RDP options
    val domain: String = "",
    val rdpWidth: Int = 0,
    val rdpHeight: Int = 0,
    val rdpSecurity: String = "any",
    val rdpIgnoreCert: Boolean = false,
    val rdpColorDepth: Int = 24,
    val gatewayHost: String = "",
    val gatewayPort: Int = 4822,
    val gatewayTls: Boolean = false,
    val isDemo: Boolean = false,
    /** JSON-encoded [com.sysadminpro.mobile.core.db.ConnExtras]: Mosh/VNC/Telnet options and SSH tunnel rules. */
    val extraJson: String = "{}",
)

@Serializable
@Entity(tableName = "credentials")
data class CredentialEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: String, // PASSWORD, PRIVATE_KEY, RDP, API_TOKEN
    val username: String = "",
    val secretEnc: String = "",
    val passphraseEnc: String = "",
    val requireAuth: Boolean = true,
    val allowedFolderIds: String = "", // empty = all folders
    val rotateDays: Int = 90,
    val lastRotatedAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long? = null,
)

@Serializable
@Entity(tableName = "known_hosts", primaryKeys = ["host", "port"])
data class KnownHostEntity(
    val host: String,
    val port: Int,
    val keyType: String,
    val fingerprint: String,
    val addedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "diagnostics", indices = [Index("folderId")])
data class DiagnosticEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long? = null,
    val connectionId: Long? = null,
    val tool: String,
    val target: String,
    val summary: String,
    val resultJson: String,
    val success: Boolean,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "assets", indices = [Index("folderId")])
data class AssetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long? = null,
    val connectionId: Long? = null,
    val hostname: String,
    val ip: String = "",
    val os: String = "",
    val services: String = "",
    val expectedPorts: String = "",
    val owner: String = "",
    val environment: String = "",
    val authorized: Boolean = false,
    val authorizationRef: String = "",
    val authorizedAt: Long? = null,
    val lastAuditAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val isDemo: Boolean = false,
)

@Serializable
@Entity(tableName = "assessments", indices = [Index("folderId")])
data class AssessmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long? = null,
    val assetId: Long? = null,
    val connectionId: Long? = null,
    val type: String,
    val target: String,
    val score: Int,
    val summary: String,
    val detailJson: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "findings", indices = [Index("folderId"), Index("assessmentId")])
data class FindingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long? = null,
    val assetId: Long? = null,
    val assessmentId: Long? = null,
    val source: String,
    val target: String = "",
    val title: String,
    val severity: String,
    val cvss: Double? = null,
    val cve: String = "",
    val description: String = "",
    val recommendation: String = "",
    val status: String = FindingStatus.OPEN,
    val statusNote: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val resolvedAt: Long? = null,
)

@Serializable
@Entity(tableName = "reports", indices = [Index("folderId")])
data class ReportEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long? = null,
    val title: String,
    val kind: String,
    val format: String,
    val filePath: String,
    val sizeBytes: Long,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "notes", indices = [Index("folderId")])
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long,
    val title: String,
    val body: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "terminal_logs", indices = [Index("folderId")])
data class TerminalLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long?,
    val connectionId: Long,
    val connectionName: String,
    val filePath: String,
    val startedAt: Long,
    val endedAt: Long,
    val sizeBytes: Long,
)

@Serializable
@Entity(tableName = "command_history", indices = [Index("connectionId")])
data class CommandHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val connectionId: Long,
    val command: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "activity", indices = [Index("timestamp"), Index("folderId")])
data class ActivityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val type: String,
    val folderId: Long? = null,
    val connectionId: Long? = null,
    val connectionType: String = "",
    val server: String = "",
    val status: String = "SUCCESS",
    val message: String,
)

object ActivityType {
    const val SSH_CONNECT = "SSH_CONNECT"; const val SSH_DISCONNECT = "SSH_DISCONNECT"
    const val RDP_CONNECT = "RDP_CONNECT"; const val RDP_DISCONNECT = "RDP_DISCONNECT"
    const val CONNECTION_FAILURE = "CONNECTION_FAILURE"
    const val PING = "PING"; const val TRACEROUTE = "TRACEROUTE"; const val MTR = "MTR"
    const val DNS = "DNS"; const val NETWORK_TOOL = "NETWORK_TOOL"
    const val SECURITY = "SECURITY_ASSESSMENT"; const val REPORT_EXPORT = "REPORT_EXPORT"
    const val FOLDER_CHANGE = "FOLDER_CHANGE"; const val BACKUP = "BACKUP"; const val RESTORE = "RESTORE"
    const val VAULT = "VAULT"
    const val REMOTE_CONNECT = "REMOTE_CONNECT"; const val REMOTE_DISCONNECT = "REMOTE_DISCONNECT"
    const val FILE_TRANSFER = "FILE_TRANSFER"; const val TUNNEL = "TUNNEL"
    val ALL = listOf(SSH_CONNECT, SSH_DISCONNECT, RDP_CONNECT, RDP_DISCONNECT, REMOTE_CONNECT, REMOTE_DISCONNECT, CONNECTION_FAILURE,
        FILE_TRANSFER, TUNNEL, PING, TRACEROUTE, MTR, DNS, NETWORK_TOOL, SECURITY, REPORT_EXPORT, FOLDER_CHANGE, BACKUP, RESTORE, VAULT)
}

/** Connection-specific settings that do not warrant their own columns. Stored in [ConnectionEntity.extraJson]. */
@Serializable
data class ConnExtras(
    val moshCommand: String = "",
    val moshPorts: String = "",
    val telnetTermType: String = "XTERM-256COLOR",
    val vncScale: String = "fit", // fit | fill | 1:1
    val vncViewOnly: Boolean = false,
    val vncShared: Boolean = true,
    val autoReconnect: Boolean = false,
    val tunnels: List<TunnelRule> = emptyList(),
) {
    companion object {
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = false }
        fun of(c: ConnectionEntity): ConnExtras = try { json.decodeFromString(serializer(), c.extraJson.ifBlank { "{}" }) } catch (_: Exception) { ConnExtras() }
        fun encode(e: ConnExtras): String = json.encodeToString(serializer(), e)
    }
}

@Serializable
data class TunnelRule(
    val id: String = java.util.UUID.randomUUID().toString(),
    val type: String = LOCAL, // LOCAL | REMOTE | DYNAMIC
    val name: String = "",
    val bindHost: String = "127.0.0.1",
    val bindPort: Int = 0,
    val destHost: String = "127.0.0.1",
    val destPort: Int = 0,
    val autoStart: Boolean = false,
) {
    fun describe(): String = when (type) {
        LOCAL -> "L $bindHost:$bindPort → $destHost:$destPort (via server)"
        REMOTE -> "R server $bindHost:$bindPort → $destHost:$destPort (this device)"
        else -> "D SOCKS5 $bindHost:$bindPort"
    }
    companion object { const val LOCAL = "LOCAL"; const val REMOTE = "REMOTE"; const val DYNAMIC = "DYNAMIC" }
}
