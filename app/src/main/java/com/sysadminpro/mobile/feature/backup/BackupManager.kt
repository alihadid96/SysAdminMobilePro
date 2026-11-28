package com.sysadminpro.mobile.feature.backup

import android.content.Context
import android.net.Uri
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AssessmentEntity
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.DiagnosticEntity
import com.sysadminpro.mobile.core.db.FindingEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.db.NoteEntity
import com.sysadminpro.mobile.core.db.ReportEntity
import com.sysadminpro.mobile.core.db.TerminalLogEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.prefs.Settings
import com.sysadminpro.mobile.core.security.KeystoreCrypto
import com.sysadminpro.mobile.core.security.PasswordCrypto
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.AppFiles
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class BackupMetadata(
    val format: String = "SysAdminMobilePro-Backup",
    val schemaVersion: Int = 1,
    val appVersion: String,
    val createdAt: Long,
    val rootFolderIds: List<Long>,
    val folders: List<FolderEntity>,
    val secretsExcluded: Boolean = true,
    val secretsToReenter: List<String>,
    val includesTerminalLogs: Boolean,
)

/** Profile as exported: identical to the entity, but vault credential references become names (never secrets). */
@Serializable
data class ExportedProfile(val profile: ConnectionEntity, val credentialName: String? = null)

@Serializable
data class SecurityExport(val assessments: List<AssessmentEntity>, val findings: List<FindingEntity>)

data class ImportPreview(
    val metadata: BackupMetadata,
    val ssh: Int,
    val rdp: Int,
    val duplicates: List<String>,
    val reports: Int,
    val logs: Int,
    val warnings: List<String>,
    val entries: Map<String, ByteArray>,
)

data class ImportResult(val folders: Int, val profiles: Int, val skippedDuplicates: Int, val secretsToReenter: List<String>)

@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val files: AppFiles,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
    private val crypto: KeystoreCrypto,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    private suspend fun descendants(rootIds: List<Long>): List<FolderEntity> {
        val all = db.folders().all()
        val out = all.filter { it.id in rootIds }.toMutableList()
        var frontier = rootIds
        while (frontier.isNotEmpty()) {
            val next = all.filter { it.parentId in frontier && out.none { o -> o.id == it.id } }
            out += next; frontier = next.map { it.id }
        }
        return out
    }

    /**
     * Writes a ZIP backup for the given root folders (with subfolders). Passwords and private keys are never
     * exported. Terminal logs are included only in password-encrypted backups.
     */
    suspend fun export(rootIds: List<Long>, out: Uri, password: CharArray?, includeLogs: Boolean): String = withContext(Dispatchers.IO) {
        val folders = descendants(rootIds)
        val ids = folders.map { it.id }.toSet()
        val conns = db.connections().all().filter { it.folderId in ids }
        val creds = db.credentials().all().associateBy { it.id }
        val secrets = conns.filter { it.credentialId != null || it.authType != "NONE" }.map {
            "${it.name} (${it.type} ${it.username}@${it.host}): " + (it.credentialId?.let { id -> "vault credential '${creds[id]?.name}' — re-enter ${if (it.authType == "KEY") "private key" else "password"}" } ?: "password prompted at connect")
        }
        val logsAllowed = includeLogs && password != null
        val meta = BackupMetadata(appVersion = com.sysadminpro.mobile.BuildConfig.VERSION_NAME, createdAt = System.currentTimeMillis(), rootFolderIds = rootIds, folders = folders,
            secretsToReenter = secrets, includesTerminalLogs = logsAllowed)
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(path: String, bytes: ByteArray) { z.putNextEntry(ZipEntry(path)); z.write(bytes); z.closeEntry() }
            fun putText(path: String, s: String) = put(path, s.toByteArray())
            putText("folder_metadata.json", json.encodeToString(meta))
            fun exported(type: String) = conns.filter { it.type == type }.map {
                ExportedProfile(it.copy(credentialId = null, lastStatus = "UNKNOWN"), it.credentialId?.let { id -> creds[id]?.name })
            }
            putText("ssh_profiles.json", json.encodeToString(exported(ConnType.SSH)))
            putText("rdp_profiles.json", json.encodeToString(exported(ConnType.RDP)))
            putText("other_profiles.json", json.encodeToString(ConnType.EXTRA.flatMap { exported(it) }))
            val s = settings.value
            putText("preferences.json", json.encodeToString(s.copy(logoPath = "")))
            ids.forEach { fid ->
                val diags = db.diagnostics().byFolder(fid)
                diags.forEach { d -> putText("network_results/${fid}_${d.tool.lowercase()}_${d.id}.json", json.encodeToString(d)) }
                val sec = SecurityExport(db.assessments().byFolder(fid), db.findings().byFolder(fid))
                if (sec.assessments.isNotEmpty() || sec.findings.isNotEmpty()) putText("security_reports/folder_$fid.json", json.encodeToString(sec))
                db.notes().byFolder(fid).forEach { n -> putText("notes/${fid}_${n.id}_${AppFiles.safeName(n.title)}.md", "# ${n.title}\n\n${n.body}\n") }
                val reports = db.reports().byFolder(fid)
                reports.forEach { r ->
                    val f = File(r.filePath)
                    if (f.exists()) put("reports/${fid}/${f.name}", f.readBytes())
                }
                putText("reports/${fid}/index.json", json.encodeToString(reports.map { it.copy(filePath = File(it.filePath).name) }))
                if (logsAllowed) {
                    db.terminalLogs().byFolder(fid).forEach { l ->
                        val f = File(l.filePath)
                        if (f.exists()) try { put("terminal_logs/${fid}/${f.name.removeSuffix(".enc")}", crypto.decryptStorage(f.readBytes())) } catch (_: Exception) {}
                    }
                }
            }
        }
        val zipBytes = bos.toByteArray()
        val outBytes = if (password != null) PasswordCrypto.encrypt(zipBytes, password) else zipBytes
        context.contentResolver.openOutputStream(out, "w")?.use { it.write(outBytes) } ?: throw IllegalStateException("Cannot write backup")
        activity.log(ActivityType.BACKUP, "Exported ${folders.size} folder(s), ${conns.size} profile(s)" + if (password != null) " (encrypted)" else "")
        "${folders.size} folder(s), ${conns.size} profile(s) exported" + if (password != null) ", AES-256 encrypted" else ""
    }

    fun isEncrypted(uri: Uri): Boolean = context.contentResolver.openInputStream(uri)?.use { s ->
        val head = ByteArray(PasswordCrypto.MAGIC.size); s.read(head); head.contentEquals(PasswordCrypto.MAGIC)
    } ?: false

    /** Reads and validates a backup without changing anything. */
    suspend fun preview(uri: Uri, password: CharArray?): ImportPreview = withContext(Dispatchers.IO) {
        var bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("Cannot read file")
        if (PasswordCrypto.isEncrypted(bytes)) {
            requireNotNull(password) { "This backup is encrypted — enter its password." }
            bytes = try { PasswordCrypto.decrypt(bytes, password) } catch (e: Exception) { throw IllegalArgumentException("Wrong password or corrupted backup") }
        }
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e = z.nextEntry
            var total = 0L
            while (e != null) {
                val name = e.name
                require(!name.contains("..") && !name.startsWith("/")) { "Invalid path in backup: $name" }
                if (!e.isDirectory) {
                    val b = z.readBytes(); total += b.size
                    require(total < 512L * 1024 * 1024) { "Backup too large" }
                    entries[name] = b
                }
                e = z.nextEntry
            }
        }
        val metaBytes = entries["folder_metadata.json"] ?: throw IllegalArgumentException("Not a SysAdmin Mobile Pro backup (folder_metadata.json missing)")
        val meta = json.decodeFromString<BackupMetadata>(String(metaBytes))
        require(meta.format == "SysAdminMobilePro-Backup") { "Unknown backup format" }
        require(meta.schemaVersion <= 1) { "Backup was created by a newer app version" }
        val ssh = entries["ssh_profiles.json"]?.let { json.decodeFromString<List<ExportedProfile>>(String(it)) }.orEmpty()
        val rdp = entries["rdp_profiles.json"]?.let { json.decodeFromString<List<ExportedProfile>>(String(it)) }.orEmpty()
        val other = entries["other_profiles.json"]?.let { json.decodeFromString<List<ExportedProfile>>(String(it)) }.orEmpty()
        val warnings = mutableListOf<String>()
        val folderIds = meta.folders.map { it.id }.toSet()
        (ssh + rdp + other).forEach { p ->
            val c = p.profile
            if (c.host.isBlank()) warnings += "${c.name}: empty host"
            if (c.port !in 1..65535) warnings += "${c.name}: invalid port ${c.port}"
            if (c.folderId !in folderIds) warnings += "${c.name}: references unknown folder"
            if (c.type !in ConnType.ALL) warnings += "${c.name}: unknown type ${c.type}"
        }
        val existing = db.connections().all()
        val dups = (ssh + rdp + other).map { it.profile }.filter { c -> existing.any { it.type == c.type && it.host.equals(c.host, true) && it.port == c.port && it.username == c.username } }
            .map { "${it.name} (${it.username}@${it.host}:${it.port})" }
        ImportPreview(meta, ssh.size + other.count { it.profile.type in ConnType.SHELL }, rdp.size + other.count { it.profile.type == ConnType.VNC }, dups, entries.keys.count { it.startsWith("reports/") && !it.endsWith("index.json") },
            entries.keys.count { it.startsWith("terminal_logs/") }, warnings, entries)
    }

    /** Restores a previewed backup. merge=true skips duplicate profiles; merge=false replaces same-named root folders. */
    suspend fun restore(p: ImportPreview, merge: Boolean, restorePreferences: Boolean): ImportResult = withContext(Dispatchers.IO) {
        val e = p.entries
        val meta = p.metadata
        val idMap = mutableMapOf<Long, Long>()
        val existingFolders = db.folders().all()
        if (!merge) {
            meta.folders.filter { it.id in meta.rootFolderIds }.forEach { root ->
                existingFolders.filter { it.name == root.name && it.parentId == null }.forEach { deleteFolderTree(it.id) }
            }
        }
        // Insert folders parent-first
        val pending = meta.folders.toMutableList()
        var guard = 0
        while (pending.isNotEmpty() && guard++ < 1000) {
            val ready = pending.filter { it.parentId == null || it.parentId !in meta.folders.map { f -> f.id } || idMap.containsKey(it.parentId) }
            if (ready.isEmpty()) break
            ready.forEach { f ->
                val parent = f.parentId?.let { idMap[it] }
                val target = if (merge) db.folders().all().firstOrNull { it.name == f.name && it.parentId == parent } else null
                idMap[f.id] = target?.id ?: db.folders().insert(f.copy(id = 0, parentId = parent, updatedAt = System.currentTimeMillis()))
            }
            pending.removeAll(ready)
        }
        val creds = db.credentials().all()
        val existing = db.connections().all()
        var added = 0; var skipped = 0
        val reenter = mutableListOf<String>()
        listOf("ssh_profiles.json", "rdp_profiles.json", "other_profiles.json").forEach { name ->
            val list = e[name]?.let { json.decodeFromString<List<ExportedProfile>>(String(it)) }.orEmpty()
            list.forEach { ep ->
                val c = ep.profile
                val fid = idMap[c.folderId] ?: return@forEach
                val dup = existing.any { it.type == c.type && it.host.equals(c.host, true) && it.port == c.port && it.username == c.username }
                if (dup && merge) { skipped++; return@forEach }
                val cred = ep.credentialName?.let { n -> creds.firstOrNull { it.name == n } }
                db.connections().insert(c.copy(id = 0, folderId = fid, credentialId = cred?.id))
                added++
                if (ep.credentialName != null && cred == null) reenter += "${c.name}: create vault credential '${ep.credentialName}' and link it"
            }
        }
        e.filterKeys { it.startsWith("network_results/") }.values.forEach { b ->
            try { val d = json.decodeFromString<DiagnosticEntity>(String(b)); db.diagnostics().insert(d.copy(id = 0, folderId = d.folderId?.let { idMap[it] }, connectionId = null)) } catch (_: Exception) {}
        }
        e.filterKeys { it.startsWith("security_reports/") }.values.forEach { b ->
            try {
                val s = json.decodeFromString<SecurityExport>(String(b))
                val aMap = mutableMapOf<Long, Long>()
                s.assessments.forEach { a -> aMap[a.id] = db.assessments().insert(a.copy(id = 0, folderId = a.folderId?.let { idMap[it] }, assetId = null, connectionId = null)) }
                db.findings().insertAll(s.findings.map { f -> f.copy(id = 0, folderId = f.folderId?.let { idMap[it] }, assetId = null, assessmentId = f.assessmentId?.let { aMap[it] }) })
            } catch (_: Exception) {}
        }
        e.filterKeys { it.startsWith("notes/") }.forEach { (path, b) ->
            val oldFid = path.removePrefix("notes/").substringBefore('_').toLongOrNull()
            val fid = oldFid?.let { idMap[it] } ?: return@forEach
            val text = String(b)
            val title = text.lineSequence().firstOrNull()?.removePrefix("# ")?.trim() ?: "Note"
            db.notes().insert(NoteEntity(folderId = fid, title = title, body = text.substringAfter("\n").trim()))
        }
        e.filterKeys { it.startsWith("reports/") && it.endsWith("/index.json") }.forEach { (path, b) ->
            val oldFid = path.removePrefix("reports/").substringBefore('/').toLongOrNull() ?: return@forEach
            val fid = idMap[oldFid] ?: return@forEach
            val list = try { json.decodeFromString<List<ReportEntity>>(String(b)) } catch (_: Exception) { emptyList() }
            list.forEach { r ->
                val data = e["reports/$oldFid/${r.filePath}"] ?: return@forEach
                val f = File(files.reportsDir(fid), r.filePath); f.writeBytes(data)
                db.reports().insert(r.copy(id = 0, folderId = fid, filePath = f.absolutePath, sizeBytes = f.length()))
            }
        }
        e.filterKeys { it.startsWith("terminal_logs/") }.forEach { (path, b) ->
            val oldFid = path.removePrefix("terminal_logs/").substringBefore('/').toLongOrNull() ?: return@forEach
            val fid = idMap[oldFid] ?: return@forEach
            val f = File(files.logsDir(fid), File(path).name + ".enc")
            f.writeBytes(crypto.encryptStorage(b))
            db.terminalLogs().insert(TerminalLogEntity(folderId = fid, connectionId = 0, connectionName = File(path).name.substringBefore('_'),
                filePath = f.absolutePath, startedAt = meta.createdAt, endedAt = meta.createdAt, sizeBytes = b.size.toLong()))
        }
        if (restorePreferences) e["preferences.json"]?.let { b ->
            try { val s = json.decodeFromString<Settings>(String(b)); settings.update { cur -> s.copy(logoPath = cur.logoPath) } } catch (_: Exception) {}
        }
        activity.log(ActivityType.RESTORE, "Restored ${idMap.size} folder(s), $added profile(s), skipped $skipped duplicate(s) (${if (merge) "merge" else "replace"})")
        ImportResult(idMap.size, added, skipped, meta.secretsToReenter + reenter)
    }

    suspend fun deleteFolderTree(id: Long) {
        db.folders().children(id).forEach { deleteFolderTree(it.id) }
        db.connections().deleteByFolder(id)
        db.diagnostics().deleteByFolder(id)
        db.folders().delete(id)
        files.folderDir(id).deleteRecursively()
    }
}
