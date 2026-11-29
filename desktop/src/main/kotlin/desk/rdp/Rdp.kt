package desk.rdp

import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.util.AppPaths
import com.sysadminpro.mobile.core.util.Fmt
import desk.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Remote Desktop on Windows uses the built-in client (mstsc.exe): the profile becomes an .rdp file and the saved
 * credential is handed to Windows Credential Manager (cmdkey) so the session signs in without a prompt.
 */
object Rdp {
    class NeedsPassword : Exception("Password required")

    fun available(): Boolean = AppPaths.isWindows

    fun rdpFile(c: ConnectionEntity, user: String): String {
        val host = Fmt.cleanHost(c.host)
        val addr = if (c.port == 3389 || c.port <= 0) host else (if (host.contains(':')) "[$host]:${c.port}" else "$host:${c.port}")
        val sb = StringBuilder()
        fun l(s: String) = sb.append(s).append("\r\n")
        l("full address:s:$addr")
        if (user.isNotBlank()) l("username:s:$user")
        if (c.rdpWidth > 0 && c.rdpHeight > 0) { l("screen mode id:i:1"); l("desktopwidth:i:${c.rdpWidth}"); l("desktopheight:i:${c.rdpHeight}"); l("smart sizing:i:1") }
        else { l("screen mode id:i:2"); l("dynamic resolution:i:1") }
        l("session bpp:i:${c.rdpColorDepth.coerceIn(15, 32)}")
        l("authentication level:i:${if (c.rdpIgnoreCert) 0 else 2}")
        l("enablecredsspsupport:i:${if (c.rdpSecurity == "rdp") 0 else 1}")
        l("prompt for credentials:i:0")
        l("redirectclipboard:i:1")
        l("autoreconnection enabled:i:1")
        l("compression:i:1")
        l("networkautodetect:i:1")
        l("bandwidthautodetect:i:1")
        return sb.toString()
    }

    /** Opens the session. Returns a status message. Throws [NeedsPassword] if no password is known and none was given. */
    suspend fun launch(c: ConnectionEntity, oneTimePassword: String? = null, askIfMissing: Boolean = true): String = withContext(Dispatchers.IO) {
        if (!available()) throw IllegalStateException("Remote Desktop needs Windows (mstsc.exe)")
        val secret = c.credentialId?.let { Graph.vault.reveal(it, c.folderId) }
        val user0 = c.username.ifBlank { secret?.username.orEmpty() }
        val user = if (c.domain.isNotBlank() && user0.isNotBlank() && !user0.contains('\\') && !user0.contains('@')) "${c.domain}\\$user0" else user0
        val pw = oneTimePassword ?: secret?.secret?.ifEmpty { null }
        val host = Fmt.cleanHost(c.host)
        if (pw == null && askIfMissing && c.authType != "NONE" && user.isNotBlank()) throw NeedsPassword()
        if (pw != null && user.isNotBlank()) {
            // Stored for TERMSRV/<host>: used by mstsc for this server only. Removed again by "Forget saved sign-in".
            ProcessBuilder("cmdkey.exe", "/generic:TERMSRV/$host", "/user:$user", "/pass:$pw").redirectErrorStream(true).start().waitFor()
        }
        val dir = File(AppPaths.home, "rdp").apply { mkdirs() }
        val f = File(dir, c.name.replace(Regex("[^A-Za-z0-9._-]+"), "_").ifEmpty { "server" } + ".rdp")
        f.writeText(rdpFile(c, user))
        ProcessBuilder("mstsc.exe", f.absolutePath).start()
        Graph.db.connections().markConnected(c.id, System.currentTimeMillis())
        Graph.activity.log(ActivityType.RDP_CONNECT, "Remote Desktop opened to ${c.host}:${c.port} (mstsc)", folderId = c.folderId,
            connectionId = c.id, connectionType = c.type, server = c.name)
        "Remote Desktop opened in a new window"
    }

    fun forget(c: ConnectionEntity) {
        try { ProcessBuilder("cmdkey.exe", "/delete:TERMSRV/${Fmt.cleanHost(c.host)}").start().waitFor() } catch (_: Exception) {}
    }
}
