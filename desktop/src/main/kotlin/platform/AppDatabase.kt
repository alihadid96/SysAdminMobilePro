package com.sysadminpro.mobile.core.db

import com.sysadminpro.mobile.core.security.KeystoreCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
private data class Snapshot(
    val version: Int = 2,
    val seq: Map<String, Long> = emptyMap(),
    val folders: List<FolderEntity> = emptyList(),
    val connections: List<ConnectionEntity> = emptyList(),
    val credentials: List<CredentialEntity> = emptyList(),
    val knownHosts: List<KnownHostEntity> = emptyList(),
    val diagnostics: List<DiagnosticEntity> = emptyList(),
    val assets: List<AssetEntity> = emptyList(),
    val assessments: List<AssessmentEntity> = emptyList(),
    val findings: List<FindingEntity> = emptyList(),
    val reports: List<ReportEntity> = emptyList(),
    val notes: List<NoteEntity> = emptyList(),
    val terminalLogs: List<TerminalLogEntity> = emptyList(),
    val commandHistory: List<CommandHistoryEntity> = emptyList(),
    val activity: List<ActivityEntity> = emptyList(),
)

/**
 * Windows implementation of the app database: the same entities and DAO interfaces as Android, kept in memory
 * and persisted as one AES-256-GCM encrypted file (key protected by Windows DPAPI). Writes are coalesced.
 */
class AppDatabase(private val file: File, private val crypto: KeystoreCrypto) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var saveJob: Job? = null
    private val lock = Any()

    inner class Table<T>(val key: String, private val idOf: (T) -> Long, private val withId: (T, Long) -> T) {
        val rows = MutableStateFlow<List<T>>(emptyList())
        var next = 1L
        fun load(list: List<T>, seq: Long?) { rows.value = list; next = maxOf(seq ?: 1L, (list.maxOfOrNull(idOf) ?: 0L) + 1) }
        fun insert(t: T): Long = synchronized(lock) {
            val id = idOf(t).takeIf { it != 0L } ?: next
            next = maxOf(next, id + 1)
            val row = withId(t, id)
            rows.update { l -> l.filterNot { idOf(it) == id } + row }
            id
        }.also { save() }
        fun update(t: T) { synchronized(lock) { rows.update { l -> l.map { if (idOf(it) == idOf(t)) t else it } } }; save() }
        fun deleteWhere(p: (T) -> Boolean) { synchronized(lock) { rows.update { l -> l.filterNot(p) } }; save() }
        fun modify(p: (T) -> Boolean, f: (T) -> T) { synchronized(lock) { rows.update { l -> l.map { if (p(it)) f(it) else it } } }; save() }
        val all get() = rows.value
    }

    private val tFolders = Table<FolderEntity>("folders", { it.id }, { t, id -> t.copy(id = id) })
    private val tConnections = Table<ConnectionEntity>("connections", { it.id }, { t, id -> t.copy(id = id) })
    private val tCredentials = Table<CredentialEntity>("credentials", { it.id }, { t, id -> t.copy(id = id) })
    private val tKnown = MutableStateFlow<List<KnownHostEntity>>(emptyList())
    private val tDiag = Table<DiagnosticEntity>("diagnostics", { it.id }, { t, id -> t.copy(id = id) })
    private val tAssets = Table<AssetEntity>("assets", { it.id }, { t, id -> t.copy(id = id) })
    private val tAssessments = Table<AssessmentEntity>("assessments", { it.id }, { t, id -> t.copy(id = id) })
    private val tFindings = Table<FindingEntity>("findings", { it.id }, { t, id -> t.copy(id = id) })
    private val tReports = Table<ReportEntity>("reports", { it.id }, { t, id -> t.copy(id = id) })
    private val tNotes = Table<NoteEntity>("notes", { it.id }, { t, id -> t.copy(id = id) })
    private val tLogs = Table<TerminalLogEntity>("terminalLogs", { it.id }, { t, id -> t.copy(id = id) })
    private val tHistory = Table<CommandHistoryEntity>("commandHistory", { it.id }, { t, id -> t.copy(id = id) })
    private val tActivity = Table<ActivityEntity>("activity", { it.id }, { t, id -> t.copy(id = id) })

    init {
        if (file.exists()) {
            val s = try {
                json.decodeFromString(Snapshot.serializer(), String(crypto.decryptStorage(file.readBytes())))
            } catch (e: Exception) {
                // Keep the unreadable file for recovery and start fresh.
                file.copyTo(File(file.parentFile, file.name + ".corrupt-" + System.currentTimeMillis()), overwrite = true)
                Snapshot()
            }
            tFolders.load(s.folders, s.seq["folders"]); tConnections.load(s.connections, s.seq["connections"])
            tCredentials.load(s.credentials, s.seq["credentials"]); tKnown.value = s.knownHosts
            tDiag.load(s.diagnostics, s.seq["diagnostics"]); tAssets.load(s.assets, s.seq["assets"])
            tAssessments.load(s.assessments, s.seq["assessments"]); tFindings.load(s.findings, s.seq["findings"])
            tReports.load(s.reports, s.seq["reports"]); tNotes.load(s.notes, s.seq["notes"])
            tLogs.load(s.terminalLogs, s.seq["terminalLogs"]); tHistory.load(s.commandHistory, s.seq["commandHistory"])
            tActivity.load(s.activity, s.seq["activity"])
        }
        Runtime.getRuntime().addShutdownHook(Thread { flush() })
    }

    private fun save() {
        synchronized(lock) {
            saveJob?.cancel()
            saveJob = scope.launch { delay(400); flush() }
        }
    }

    /** Writes the encrypted snapshot atomically. */
    fun flush() {
        val bytes = synchronized(lock) {
            // Keep the activity log bounded.
            if (tActivity.all.size > 20_000) tActivity.rows.value = tActivity.all.sortedByDescending { it.timestamp }.take(15_000)
            if (tHistory.all.size > 20_000) tHistory.rows.value = tHistory.all.takeLast(15_000)
            val s = Snapshot(
                seq = listOf(tFolders, tConnections, tCredentials, tDiag, tAssets, tAssessments, tFindings, tReports, tNotes, tLogs, tHistory, tActivity)
                    .associate { it.key to it.next },
                folders = tFolders.all, connections = tConnections.all, credentials = tCredentials.all, knownHosts = tKnown.value,
                diagnostics = tDiag.all, assets = tAssets.all, assessments = tAssessments.all, findings = tFindings.all,
                reports = tReports.all, notes = tNotes.all, terminalLogs = tLogs.all, commandHistory = tHistory.all, activity = tActivity.all,
            )
            crypto.encryptStorage(json.encodeToString(Snapshot.serializer(), s).toByteArray())
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun <T> Flow<List<T>>.sortedByName(name: (T) -> String) = map { l -> l.sortedBy { name(it).lowercase() } }

    // ---------------------------------------------------------------- DAOs

    private val folderDao = object : FolderDao {
        override fun observeAll() = tFolders.rows.sortedByName { it.name }
        override suspend fun all() = tFolders.all.sortedBy { it.name.lowercase() }
        override fun observe(id: Long) = tFolders.rows.map { l -> l.firstOrNull { it.id == id } }
        override suspend fun get(id: Long) = tFolders.all.firstOrNull { it.id == id }
        override suspend fun children(parentId: Long) = tFolders.all.filter { it.parentId == parentId }
        override suspend fun insert(f: FolderEntity) = tFolders.insert(f)
        override suspend fun update(f: FolderEntity) = tFolders.update(f)
        override suspend fun delete(id: Long) = tFolders.deleteWhere { it.id == id }
    }

    private val connectionDao = object : ConnectionDao {
        override fun observeAll() = tConnections.rows.sortedByName { it.name }
        override suspend fun all() = tConnections.all
        override fun observeByFolder(folderId: Long) = tConnections.rows.map { l -> l.filter { it.folderId == folderId }.sortedBy { it.name.lowercase() } }
        override suspend fun byFolder(folderId: Long) = tConnections.all.filter { it.folderId == folderId }
        override suspend fun get(id: Long) = tConnections.all.firstOrNull { it.id == id }
        override fun observe(id: Long) = tConnections.rows.map { l -> l.firstOrNull { it.id == id } }
        override suspend fun byCredential(credId: Long) = tConnections.all.filter { it.credentialId == credId }
        override suspend fun insert(c: ConnectionEntity) = tConnections.insert(c)
        override suspend fun update(c: ConnectionEntity) = tConnections.update(c)
        override suspend fun delete(id: Long) = tConnections.deleteWhere { it.id == id }
        override suspend fun deleteByFolder(folderId: Long) = tConnections.deleteWhere { it.folderId == folderId }
        override suspend fun updateStatus(id: Long, status: String, at: Long, latency: Long?) =
            tConnections.modify({ it.id == id }) { it.copy(lastStatus = status, lastCheckedAt = at, lastLatencyMs = latency) }
        override suspend fun markConnected(id: Long, at: Long) = tConnections.modify({ it.id == id }) { it.copy(lastConnectedAt = at) }
        override suspend fun move(id: Long, folderId: Long) = tConnections.modify({ it.id == id }) { it.copy(folderId = folderId) }
    }

    private val credentialDao = object : CredentialDao {
        override fun observeAll() = tCredentials.rows.sortedByName { it.name }
        override suspend fun all() = tCredentials.all
        override suspend fun get(id: Long) = tCredentials.all.firstOrNull { it.id == id }
        override suspend fun insert(c: CredentialEntity) = tCredentials.insert(c)
        override suspend fun update(c: CredentialEntity) = tCredentials.update(c)
        override suspend fun delete(id: Long) = tCredentials.deleteWhere { it.id == id }
        override suspend fun markUsed(id: Long, at: Long) = tCredentials.modify({ it.id == id }) { it.copy(lastUsedAt = at) }
    }

    private val knownHostDao = object : KnownHostDao {
        override fun observeAll(): Flow<List<KnownHostEntity>> = tKnown.map { l -> l.sortedBy { it.host } }
        override suspend fun get(host: String, port: Int) = tKnown.value.firstOrNull { it.host == host && it.port == port }
        override suspend fun upsert(k: KnownHostEntity) { synchronized(lock) { tKnown.update { l -> l.filterNot { it.host == k.host && it.port == k.port } + k } }; save() }
        override suspend fun delete(k: KnownHostEntity) { synchronized(lock) { tKnown.update { l -> l.filterNot { it.host == k.host && it.port == k.port } } }; save() }
    }

    private val diagnosticDao = object : DiagnosticDao {
        private fun recent(l: List<DiagnosticEntity>) = l.sortedByDescending { it.createdAt }
        override fun observeRecent(limit: Int) = tDiag.rows.map { recent(it).take(limit) }
        override fun observeByFolder(folderId: Long) = tDiag.rows.map { l -> recent(l.filter { it.folderId == folderId }) }
        override suspend fun byFolder(folderId: Long) = recent(tDiag.all.filter { it.folderId == folderId })
        override suspend fun all() = recent(tDiag.all)
        override suspend fun get(id: Long) = tDiag.all.firstOrNull { it.id == id }
        override suspend fun byConnection(cid: Long) = recent(tDiag.all.filter { it.connectionId == cid })
        override suspend fun insert(d: DiagnosticEntity) = tDiag.insert(d)
        override suspend fun delete(id: Long) = tDiag.deleteWhere { it.id == id }
        override suspend fun deleteByFolder(folderId: Long) = tDiag.deleteWhere { it.folderId == folderId }
    }

    private val assetDao = object : AssetDao {
        override fun observeAll() = tAssets.rows.sortedByName { it.hostname }
        override suspend fun all() = tAssets.all
        override suspend fun byFolder(folderId: Long) = tAssets.all.filter { it.folderId == folderId }
        override suspend fun get(id: Long) = tAssets.all.firstOrNull { it.id == id }
        override suspend fun findByHost(h: String) = tAssets.all.firstOrNull { it.hostname == h || it.ip == h }
        override suspend fun insert(a: AssetEntity) = tAssets.insert(a)
        override suspend fun update(a: AssetEntity) = tAssets.update(a)
        override suspend fun delete(id: Long) = tAssets.deleteWhere { it.id == id }
    }

    private val assessmentDao = object : AssessmentDao {
        private fun recent(l: List<AssessmentEntity>) = l.sortedByDescending { it.createdAt }
        override fun observeAll() = tAssessments.rows.map { recent(it) }
        override suspend fun all() = recent(tAssessments.all)
        override fun observeByFolder(folderId: Long) = tAssessments.rows.map { l -> recent(l.filter { it.folderId == folderId }) }
        override suspend fun byFolder(folderId: Long) = recent(tAssessments.all.filter { it.folderId == folderId })
        override suspend fun get(id: Long) = tAssessments.all.firstOrNull { it.id == id }
        override suspend fun insert(a: AssessmentEntity) = tAssessments.insert(a)
        override suspend fun delete(id: Long) = tAssessments.deleteWhere { it.id == id }
    }

    private val findingDao = object : FindingDao {
        private fun recent(l: List<FindingEntity>) = l.sortedByDescending { it.createdAt }
        override fun observeAll() = tFindings.rows.map { recent(it) }
        override suspend fun all() = recent(tFindings.all)
        override fun observeByFolder(folderId: Long) = tFindings.rows.map { l -> recent(l.filter { it.folderId == folderId }) }
        override suspend fun byFolder(folderId: Long) = tFindings.all.filter { it.folderId == folderId }
        override suspend fun byAssessment(aid: Long) = tFindings.all.filter { it.assessmentId == aid }
        override suspend fun get(id: Long) = tFindings.all.firstOrNull { it.id == id }
        override suspend fun insert(f: FindingEntity) = tFindings.insert(f)
        override suspend fun insertAll(f: List<FindingEntity>) { f.forEach { tFindings.insert(it) } }
        override suspend fun update(f: FindingEntity) = tFindings.update(f)
        override suspend fun delete(id: Long) = tFindings.deleteWhere { it.id == id }
    }

    private val reportDao = object : ReportDao {
        override fun observeAll() = tReports.rows.map { l -> l.sortedByDescending { it.createdAt } }
        override fun observeByFolder(folderId: Long) = tReports.rows.map { l -> l.filter { it.folderId == folderId }.sortedByDescending { it.createdAt } }
        override suspend fun byFolder(folderId: Long) = tReports.all.filter { it.folderId == folderId }
        override suspend fun insert(r: ReportEntity) = tReports.insert(r)
        override suspend fun delete(id: Long) = tReports.deleteWhere { it.id == id }
    }

    private val noteDao = object : NoteDao {
        override fun observeByFolder(folderId: Long) = tNotes.rows.map { l -> l.filter { it.folderId == folderId }.sortedByDescending { it.updatedAt } }
        override suspend fun byFolder(folderId: Long) = tNotes.all.filter { it.folderId == folderId }
        override suspend fun insert(n: NoteEntity) = tNotes.insert(n)
        override suspend fun update(n: NoteEntity) = tNotes.update(n)
        override suspend fun delete(id: Long) = tNotes.deleteWhere { it.id == id }
    }

    private val terminalLogDao = object : TerminalLogDao {
        override fun observeAll() = tLogs.rows.map { l -> l.sortedByDescending { it.startedAt } }
        override fun observeByFolder(folderId: Long) = tLogs.rows.map { l -> l.filter { it.folderId == folderId }.sortedByDescending { it.startedAt } }
        override suspend fun byFolder(folderId: Long) = tLogs.all.filter { it.folderId == folderId }
        override suspend fun byConnection(cid: Long) = tLogs.all.filter { it.connectionId == cid }
        override suspend fun insert(t: TerminalLogEntity) = tLogs.insert(t)
        override suspend fun delete(id: Long) = tLogs.deleteWhere { it.id == id }
    }

    private val commandHistoryDao = object : CommandHistoryDao {
        override suspend fun recent(cid: Long) = tHistory.all.filter { it.connectionId == cid }.sortedByDescending { it.createdAt }.take(200)
        override suspend fun insert(c: CommandHistoryEntity) { tHistory.insert(c) }
        override suspend fun clear(cid: Long) = tHistory.deleteWhere { it.connectionId == cid }
    }

    private val activityDao = object : ActivityDao {
        private fun recent(l: List<ActivityEntity>) = l.sortedByDescending { it.timestamp }
        override fun observeRecent(limit: Int) = tActivity.rows.map { recent(it).take(limit) }
        override fun observeSince(since: Long) = tActivity.rows.map { l -> recent(l.filter { it.timestamp >= since }).take(2000) }
        override fun observeByFolder(folderId: Long) = tActivity.rows.map { l -> recent(l.filter { it.folderId == folderId }).take(500) }
        override suspend fun byFolder(folderId: Long) = recent(tActivity.all.filter { it.folderId == folderId })
        override suspend fun byConnection(cid: Long) = recent(tActivity.all.filter { it.connectionId == cid })
        override suspend fun insert(a: ActivityEntity) { tActivity.insert(a) }
        override suspend fun prune(before: Long) = tActivity.deleteWhere { it.timestamp < before }
    }

    fun folders(): FolderDao = folderDao
    fun connections(): ConnectionDao = connectionDao
    fun credentials(): CredentialDao = credentialDao
    fun knownHosts(): KnownHostDao = knownHostDao
    fun diagnostics(): DiagnosticDao = diagnosticDao
    fun assets(): AssetDao = assetDao
    fun assessments(): AssessmentDao = assessmentDao
    fun findings(): FindingDao = findingDao
    fun reports(): ReportDao = reportDao
    fun notes(): NoteDao = noteDao
    fun terminalLogs(): TerminalLogDao = terminalLogDao
    fun commandHistory(): CommandHistoryDao = commandHistoryDao
    fun activity(): ActivityDao = activityDao
}
