package desk.files

import android.content.Context
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.net.Alerts
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.VaultLockedException
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.AppPaths
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.session.SessionService
import com.sysadminpro.mobile.feature.ssh.NeedsPasswordException
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.proto.sftp.SftpCore
import com.sysadminpro.mobile.proto.sftp.TransferControl
import com.sysadminpro.mobile.proto.sftp.TransferOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.SFTPClient
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

@Serializable
data class TransferRecord(
    val id: String = UUID.randomUUID().toString(),
    val connectionId: Long,
    val connectionName: String,
    val upload: Boolean,
    val name: String,
    val remotePath: String,
    val localPath: String,
    val size: Long,
    val transferred: Long = 0,
    val status: String = QUEUED,
    val error: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
    val avgBytesPerSec: Long = 0,
) {
    companion object { const val QUEUED = "QUEUED"; const val RUNNING = "RUNNING"; const val PAUSED = "PAUSED"; const val DONE = "DONE"; const val FAILED = "FAILED"; const val CANCELLED = "CANCELLED" }
    val active get() = status == QUEUED || status == RUNNING
}

class TransferItem(initial: TransferRecord) {
    val state = MutableStateFlow(initial)
    val speed = MutableStateFlow(0L)
    internal var ctl = TransferControl()
    internal var job: Job? = null
    val etaSeconds: Long? get() { val s = speed.value; val r = state.value; return if (s > 0 && r.size > 0) (r.size - r.transferred) / s else null }
}

class SftpNeedsPasswordException : Exception("Password required")

class SftpConnection(val connection: ConnectionEntity, val ssh: SSHClient, val browser: SFTPClient) {
    var refs = 0
    fun alive() = ssh.isConnected && ssh.isAuthenticated
}

/** Resumable SFTP transfers between this PC and servers, with progress, speed, ETA, pause/resume/cancel and history. */
class TransferManager(
    private val db: AppDatabase,
    private val sshManager: SshManager,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
) {
    private val ctx = Context()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val historyFile = File(AppPaths.home, "transfer_history.json")
    private val poolLock = Mutex()
    private val pool = HashMap<Long, SftpConnection>()
    private val passwords = HashMap<Long, String>()
    private val slots = Semaphore(3)

    private val _items = MutableStateFlow<List<TransferItem>>(emptyList())
    val items: StateFlow<List<TransferItem>> = _items.asStateFlow()
    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<TransferRecord>> = _history.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events: SharedFlow<String> = _events

    init { SessionService.providers.add { runningCount() } }

    fun runningCount() = _items.value.count { it.state.value.active }

    suspend fun acquire(c: ConnectionEntity, password: String? = null): SftpConnection = withContext(Dispatchers.IO) {
        poolLock.withLock {
            if (password != null) passwords[c.id] = password
            pool[c.id]?.let { if (it.alive()) { it.refs++; return@withLock it } else { runCatching { it.ssh.disconnect() }; pool.remove(c.id) } }
            val client = try { sshManager.connectClient(c, passwords[c.id]) } catch (e: NeedsPasswordException) { throw SftpNeedsPasswordException() }
            SftpConnection(c, client, client.newSFTPClient()).also { it.refs = 1; pool[c.id] = it }
        }
    }

    fun release(connId: Long) {
        scope.launch {
            poolLock.withLock {
                val p = pool[connId] ?: return@withLock
                p.refs--
                if (p.refs <= 0) { pool.remove(connId); runCatching { p.browser.close() }; runCatching { p.ssh.disconnect() } }
            }
        }
    }

    fun download(c: ConnectionEntity, remotePath: String, size: Long, localDir: File) {
        val name = remotePath.substringAfterLast('/')
        var target = File(localDir, name)
        var n = 1
        while (target.exists()) { target = File(localDir, name.substringBeforeLast('.', name) + " ($n)" + (if (name.contains('.')) "." + name.substringAfterLast('.') else "")); n++ }
        enqueue(TransferRecord(connectionId = c.id, connectionName = c.name, upload = false, name = target.name, remotePath = remotePath, localPath = target.absolutePath, size = size), c)
    }

    fun upload(c: ConnectionEntity, local: File, remoteDir: String) {
        if (local.isDirectory) {
            // Upload a folder recursively: create the directory tree on the server, then queue its files.
            scope.launch {
                try {
                    val conn = acquire(c)
                    try {
                        local.walkTopDown().forEach { f ->
                            val rel = f.relativeTo(local.parentFile).invariantSeparatorsPath
                            val remote = SftpCore.join(remoteDir, rel)
                            if (f.isDirectory) runCatching { conn.browser.mkdirs(remote) }
                            else enqueue(TransferRecord(connectionId = c.id, connectionName = c.name, upload = true, name = rel, remotePath = remote, localPath = f.absolutePath, size = f.length()), c)
                        }
                    } finally { release(c.id) }
                } catch (e: Exception) { _events.tryEmit("Folder upload failed: ${SshManager.friendly(e)}") }
            }
            return
        }
        enqueue(TransferRecord(connectionId = c.id, connectionName = c.name, upload = true, name = local.name, remotePath = SftpCore.join(remoteDir, local.name),
            localPath = local.absolutePath, size = local.length()), c)
    }

    /** Downloads a remote directory recursively into [localDir]. */
    fun downloadDir(c: ConnectionEntity, remoteDir: String, localDir: File) {
        scope.launch {
            try {
                val conn = acquire(c)
                try {
                    fun walk(r: String, l: File) {
                        l.mkdirs()
                        conn.browser.ls(r).filter { it.name != "." && it.name != ".." }.forEach { e ->
                            if (e.isDirectory) walk(e.path, File(l, e.name))
                            else enqueue(TransferRecord(connectionId = c.id, connectionName = c.name, upload = false, name = e.name, remotePath = e.path,
                                localPath = File(l, e.name).absolutePath, size = e.attributes.size), c)
                        }
                    }
                    walk(remoteDir, File(localDir, remoteDir.trimEnd('/').substringAfterLast('/').ifEmpty { "root" }))
                } finally { release(c.id) }
            } catch (e: Exception) { _events.tryEmit("Folder download failed: ${SshManager.friendly(e)}") }
        }
    }

    private fun enqueue(rec: TransferRecord, c: ConnectionEntity) {
        val item = TransferItem(rec)
        _items.update { it + item }
        start(item, c, resume = false)
    }

    private fun start(item: TransferItem, c: ConnectionEntity, resume: Boolean) {
        item.ctl = TransferControl()
        item.state.update { it.copy(status = TransferRecord.QUEUED, error = "") }
        item.job = scope.launch { slots.withPermit { runTransfer(item, c, resume) } }
    }

    fun pause(item: TransferItem) { item.ctl.paused = true; if (item.state.value.status == TransferRecord.QUEUED) { item.job?.cancel(); item.state.update { it.copy(status = TransferRecord.PAUSED) } } }

    fun resume(item: TransferItem) {
        val r = item.state.value
        if (r.status != TransferRecord.PAUSED && r.status != TransferRecord.FAILED) return
        scope.launch {
            val c = db.connections().get(r.connectionId) ?: run { item.state.update { it.copy(status = TransferRecord.FAILED, error = "Profile deleted") }; return@launch }
            start(item, c, resume = true)
        }
    }

    fun cancel(item: TransferItem) {
        item.ctl.cancelled = true
        if (item.state.value.status != TransferRecord.RUNNING) finish(item, TransferRecord.CANCELLED, "")
    }

    fun clearFinished() { _items.update { l -> l.filter { it.state.value.active || it.state.value.status == TransferRecord.PAUSED } } }
    fun clearHistory() { _history.value = emptyList(); saveHistory() }

    private suspend fun runTransfer(item: TransferItem, c: ConnectionEntity, resume: Boolean) {
        val r0 = item.state.value
        val conn = try { acquire(c) } catch (e: Exception) {
            finish(item, TransferRecord.FAILED, when (e) {
                is SftpNeedsPasswordException -> "Password required — open the file manager to sign in"
                is VaultLockedException -> "Credential vault is locked — unlock it and resume"
                else -> SshManager.friendly(e)
            }); return
        }
        var sftp: SFTPClient? = null
        try {
            sftp = conn.ssh.newSFTPClient()
            val local = File(r0.localPath)
            if (r0.upload) {
                val offset = if (resume) SftpCore.remoteSize(sftp, r0.remotePath) else 0L
                item.state.update { it.copy(status = TransferRecord.RUNNING, transferred = offset, size = local.length()) }
                FileInputStream(local).use { inp ->
                    var left = offset
                    while (left > 0) { val k = inp.skip(left); if (k <= 0) break; left -= k }
                    complete(item, SftpCore.upload(sftp, inp, r0.remotePath, offset, item.ctl, progress(item)))
                }
            } else {
                val offset = if (resume && local.exists()) local.length() else 0L
                val size = if (r0.size >= 0) r0.size else SftpCore.remoteSize(sftp, r0.remotePath)
                item.state.update { it.copy(status = TransferRecord.RUNNING, transferred = offset, size = size) }
                local.parentFile?.mkdirs()
                FileOutputStream(local, offset > 0).use { o -> complete(item, SftpCore.download(sftp, r0.remotePath, offset, o, item.ctl, progress(item))) }
            }
        } catch (e: Exception) {
            val m = e.message.orEmpty()
            finish(item, TransferRecord.FAILED, when {
                m.contains("Permission denied", true) -> "Permission denied on the server"
                m.contains("No such file", true) -> "File or folder not found"
                m.contains("space", true) -> "No space left on the destination"
                else -> SshManager.friendly(e)
            })
        } finally {
            runCatching { sftp?.close() }
            release(c.id)
        }
    }

    private fun progress(item: TransferItem): (Long) -> Unit {
        var lastAt = System.currentTimeMillis(); var lastPos = item.state.value.transferred
        return { pos ->
            val now = System.currentTimeMillis()
            if (now - lastAt >= 400) {
                val inst = (pos - lastPos) * 1000 / (now - lastAt)
                item.speed.value = if (item.speed.value == 0L) inst else (item.speed.value * 3 + inst) / 4
                lastAt = now; lastPos = pos
                item.state.update { it.copy(transferred = pos) }
            }
        }
    }

    private fun complete(item: TransferItem, outcome: TransferOutcome) {
        when (outcome) {
            TransferOutcome.COMPLETED -> finish(item, TransferRecord.DONE, "")
            TransferOutcome.PAUSED -> item.state.update { it.copy(status = TransferRecord.PAUSED) }
            TransferOutcome.CANCELLED -> finish(item, TransferRecord.CANCELLED, "")
        }
    }

    private fun finish(item: TransferItem, status: String, error: String) {
        val now = System.currentTimeMillis()
        item.state.update {
            val done = if (status == TransferRecord.DONE && it.size > 0) it.size else it.transferred
            val secs = ((now - it.createdAt) / 1000).coerceAtLeast(1)
            it.copy(status = status, error = error, finishedAt = now, transferred = done, avgBytesPerSec = done / secs)
        }
        item.speed.value = 0
        val r = item.state.value
        if (status == TransferRecord.CANCELLED && !r.upload) runCatching { File(r.localPath).delete() }
        _history.update { (listOf(r) + it).take(500) }
        saveHistory()
        val verb = if (r.upload) "Upload" else "Download"
        val msg = when (status) {
            TransferRecord.DONE -> "$verb complete: ${r.name} (${Fmt.bytes(r.transferred)})"
            TransferRecord.FAILED -> "$verb failed: ${r.name} — $error"
            else -> "$verb cancelled: ${r.name}"
        }
        _events.tryEmit(msg)
        activity.log(ActivityType.FILE_TRANSFER, "$msg [${r.remotePath}]", status = if (status == TransferRecord.DONE) "SUCCESS" else "FAILURE",
            connectionId = r.connectionId, connectionType = ConnType.SSH, server = r.connectionName)
        if (settings.value.transferNotifications && status != TransferRecord.CANCELLED) Alerts.post(ctx, if (status == TransferRecord.DONE) "Transfer complete" else "Transfer failed", msg)
    }

    private fun loadHistory(): List<TransferRecord> = try {
        if (historyFile.exists()) json.decodeFromString(ListSerializer(TransferRecord.serializer()), historyFile.readText()) else emptyList()
    } catch (_: Exception) { emptyList() }

    private fun saveHistory() { runCatching { historyFile.writeText(json.encodeToString(ListSerializer(TransferRecord.serializer()), _history.value)) } }
}
