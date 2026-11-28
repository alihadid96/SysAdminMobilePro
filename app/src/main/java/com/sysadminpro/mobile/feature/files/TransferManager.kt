package com.sysadminpro.mobile.feature.files

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.sysadminpro.mobile.MainActivity
import com.sysadminpro.mobile.R
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.net.Alerts
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.proto.sftp.SftpCore
import com.sysadminpro.mobile.proto.sftp.TransferControl
import com.sysadminpro.mobile.proto.sftp.TransferOutcome
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.SFTPClient
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class TransferRecord(
    val id: String = UUID.randomUUID().toString(),
    val connectionId: Long,
    val connectionName: String,
    val upload: Boolean,
    val name: String,
    val remotePath: String,
    val localUri: String,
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
    val speed = MutableStateFlow(0L) // bytes/s
    internal var ctl = TransferControl()
    internal var job: Job? = null
    val etaSeconds: Long? get() { val s = speed.value; val r = state.value; return if (s > 0 && r.size > 0) (r.size - r.transferred) / s else null }
}

class SftpNeedsPasswordException : Exception("Password required")

/** One SSH connection per profile shared by the file browser and its transfers (each transfer uses its own SFTP channel). */
class SftpConnection(val connection: ConnectionEntity, val ssh: SSHClient, val browser: SFTPClient) {
    var refs = 0
    fun alive() = ssh.isConnected && ssh.isAuthenticated
}

/**
 * Queued, resumable SFTP transfers with progress/speed/ETA, running in a foreground service
 * so they continue while the app is in the background. History is persisted locally.
 */
@Singleton
class TransferManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val sshManager: SshManager,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val historyFile = File(context.filesDir, "transfer_history.json")
    private val poolLock = Mutex()
    private val pool = HashMap<Long, SftpConnection>()
    private val passwords = HashMap<Long, String>()
    private val slots = Semaphore(2)

    private val _items = MutableStateFlow<List<TransferItem>>(emptyList())
    val items: StateFlow<List<TransferItem>> = _items.asStateFlow()
    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<TransferRecord>> = _history.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events: SharedFlow<String> = _events

    fun runningCount() = _items.value.count { it.state.value.active }

    // ------------------------------------------------------------ connection pool

    /** Opens (or reuses) the profile's SSH+SFTP connection. All network work happens on the IO dispatcher. */
    suspend fun acquire(c: ConnectionEntity, password: String? = null): SftpConnection = kotlinx.coroutines.withContext(Dispatchers.IO) { acquireIo(c, password) }

    private suspend fun acquireIo(c: ConnectionEntity, password: String?): SftpConnection = poolLock.withLock {
        if (password != null) passwords[c.id] = password
        pool[c.id]?.let { if (it.alive()) { it.refs++; return@withLock it } else { try { it.ssh.disconnect() } catch (_: Exception) {}; pool.remove(c.id) } }
        val client = try { sshManager.connectClient(c, passwords[c.id]) } catch (e: com.sysadminpro.mobile.feature.ssh.NeedsPasswordException) { throw SftpNeedsPasswordException() }
        val conn = SftpConnection(c, client, client.newSFTPClient())
        conn.refs = 1
        pool[c.id] = conn
        conn
    }

    fun release(connId: Long) {
        scope.launch {
            poolLock.withLock {
                val p = pool[connId] ?: return@withLock
                p.refs--
                if (p.refs <= 0) { pool.remove(connId); try { p.browser.close() } catch (_: Exception) {}; try { p.ssh.disconnect() } catch (_: Exception) {} }
            }
        }
    }

    // ------------------------------------------------------------ queueing

    fun download(c: ConnectionEntity, remotePath: String, name: String, size: Long, localDir: Uri) {
        val dir = DocumentFile.fromTreeUri(context, localDir) ?: throw IllegalStateException("Choose a download folder first")
        val target = dir.createFile(mimeFor(name), name) ?: throw IllegalStateException("Cannot create $name in the download folder")
        enqueue(TransferRecord(connectionId = c.id, connectionName = c.name, upload = false, name = target.name ?: name, remotePath = remotePath,
            localUri = target.uri.toString(), size = size), c)
    }

    fun upload(c: ConnectionEntity, localUri: Uri, remoteDir: String) {
        val doc = DocumentFile.fromSingleUri(context, localUri)
        val name = doc?.name ?: localUri.lastPathSegment?.substringAfterLast('/') ?: "upload.bin"
        enqueue(TransferRecord(connectionId = c.id, connectionName = c.name, upload = true, name = name, remotePath = SftpCore.join(remoteDir, name),
            localUri = localUri.toString(), size = doc?.length() ?: -1), c)
    }

    private fun enqueue(rec: TransferRecord, c: ConnectionEntity) {
        val item = TransferItem(rec)
        _items.update { it + item }
        start(item, c, resume = false)
    }

    private fun start(item: TransferItem, c: ConnectionEntity, resume: Boolean) {
        item.ctl = TransferControl()
        item.state.update { it.copy(status = TransferRecord.QUEUED, error = "") }
        TransferService.refresh(context, this)
        item.job = scope.launch {
            slots.withPermit { runTransfer(item, c, resume) }
            TransferService.refresh(context, this@TransferManager)
        }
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

    fun clearFinished() {
        _items.update { list -> list.filter { it.state.value.active || it.state.value.status == TransferRecord.PAUSED } }
    }

    fun clearHistory() { _history.value = emptyList(); saveHistory() }

    // ------------------------------------------------------------ execution

    private suspend fun runTransfer(item: TransferItem, c: ConnectionEntity, resume: Boolean) {
        val r0 = item.state.value
        val conn = try { acquire(c) } catch (e: Exception) {
            finish(item, TransferRecord.FAILED, when (e) {
                is SftpNeedsPasswordException -> "Password required — open the file manager to sign in"
                is com.sysadminpro.mobile.core.security.VaultLockedException -> "Credential vault is locked — open the file manager and unlock it, then resume"
                else -> SshManager.friendly(e)
            }); return
        }
        var sftp: SFTPClient? = null
        try {
            sftp = conn.ssh.newSFTPClient()
            val uri = Uri.parse(r0.localUri)
            val offset: Long
            if (r0.upload) {
                offset = if (resume) SftpCore.remoteSize(sftp, r0.remotePath) else 0L
                val size = if (r0.size > 0) r0.size else DocumentFile.fromSingleUri(context, uri)?.length() ?: -1
                item.state.update { it.copy(status = TransferRecord.RUNNING, transferred = offset, size = size) }
                val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Cannot read local file")
                input.use { inp ->
                    var left = offset
                    while (left > 0) { val k = inp.skip(left); if (k <= 0) break; left -= k }
                    val outcome = SftpCore.upload(sftp, inp, r0.remotePath, offset, item.ctl, progress(item))
                    complete(item, outcome)
                }
            } else {
                offset = if (resume) DocumentFile.fromSingleUri(context, uri)?.length() ?: 0L else 0L
                val size = if (r0.size >= 0) r0.size else SftpCore.remoteSize(sftp, r0.remotePath)
                item.state.update { it.copy(status = TransferRecord.RUNNING, transferred = offset, size = size) }
                val out = context.contentResolver.openOutputStream(uri, if (offset > 0) "wa" else "wt") ?: throw IllegalStateException("Cannot write local file")
                out.use { o -> complete(item, SftpCore.download(sftp, r0.remotePath, offset, o, item.ctl, progress(item))) }
            }
        } catch (e: Exception) {
            finish(item, TransferRecord.FAILED, friendlyError(e))
        } finally {
            try { sftp?.close() } catch (_: Exception) {}
            release(c.id)
        }
    }

    private fun friendlyError(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("Permission denied", true) -> "Permission denied on the server"
            m.contains("No such file", true) -> "File or folder not found"
            m.contains("No space", true) || m.contains("quota", true) -> "No space left on the destination"
            else -> SshManager.friendly(e)
        }
    }

    private fun progress(item: TransferItem): (Long) -> Unit {
        var lastAt = System.currentTimeMillis(); var lastPos = item.state.value.transferred
        return { pos ->
            val now = System.currentTimeMillis()
            if (now - lastAt >= 500) {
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
        if (status == TransferRecord.CANCELLED && !r.upload) try { DocumentFile.fromSingleUri(context, Uri.parse(r.localUri))?.delete() } catch (_: Exception) {}
        _history.update { (listOf(r) + it).take(300) }
        saveHistory()
        val verb = if (r.upload) "Upload" else "Download"
        val msg = when (status) {
            TransferRecord.DONE -> "$verb complete: ${r.name} (${Fmt.bytes(r.transferred)})"
            TransferRecord.FAILED -> "$verb failed: ${r.name} — $error"
            else -> "$verb cancelled: ${r.name}"
        }
        _events.tryEmit(msg)
        activity.log(ActivityType.FILE_TRANSFER, msg + " [${r.remotePath}]", status = if (status == TransferRecord.DONE) "SUCCESS" else "FAILURE",
            connectionId = r.connectionId, connectionType = ConnType.SSH, server = r.connectionName)
        if (settings.value.transferNotifications && status != TransferRecord.CANCELLED) Alerts.post(context, if (status == TransferRecord.DONE) "Transfer complete" else "Transfer failed", msg)
    }

    private fun loadHistory(): List<TransferRecord> = try {
        if (historyFile.exists()) json.decodeFromString<List<TransferRecord>>(historyFile.readText()) else emptyList()
    } catch (_: Exception) { emptyList() }

    private fun saveHistory() { try { historyFile.writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(TransferRecord.serializer()), _history.value)) } catch (_: Exception) {} }

    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /** Text for the foreground notification. */
    fun summary(): Pair<String, Int> {
        val running = _items.value.filter { it.state.value.status == TransferRecord.RUNNING }
        val queued = _items.value.count { it.state.value.status == TransferRecord.QUEUED }
        val total = running.sumOf { it.state.value.size.coerceAtLeast(0) }
        val done = running.sumOf { it.state.value.transferred }
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        val speed = running.sumOf { it.speed.value }
        val text = "${running.size} running${if (queued > 0) ", $queued queued" else ""} · ${Fmt.bytes(speed)}/s"
        return text to pct
    }
}

/** Foreground service (dataSync) that keeps SFTP transfers running in the background with a progress notification. */
class TransferService : Service() {
    private var ticker: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("InlinedApi")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val mgr = manager ?: run { stopSelf(); return START_NOT_STICKY }
        ensureChannel(this)
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try { ServiceCompat.startForeground(this, NOTIF_ID, build(mgr), type) } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (ticker == null) ticker = scope.launch {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            while (isActive) {
                delay(1000)
                if (mgr.runningCount() == 0) { stopSelf(); break }
                nm.notify(NOTIF_ID, build(mgr))
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { ticker?.cancel(); super.onDestroy() }

    private fun build(mgr: TransferManager): Notification {
        val (text, pct) = mgr.summary()
        val pi = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("SFTP transfers")
            .setContentText(text)
            .setProgress(100, pct, pct == 0)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL = "transfers"
        const val NOTIF_ID = 1002
        @Volatile private var manager: TransferManager? = null

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "File transfers", NotificationManager.IMPORTANCE_LOW))
        }

        fun refresh(context: Context, mgr: TransferManager) {
            manager = mgr
            if (mgr.runningCount() > 0) try { ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java)) } catch (_: Exception) {}
        }
    }
}
