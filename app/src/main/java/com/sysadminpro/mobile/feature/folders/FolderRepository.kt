package com.sysadminpro.mobile.feature.folders

import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.DiagnosticEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.db.NoteEntity
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.feature.backup.BackupManager
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FolderRepository @Inject constructor(
    private val db: AppDatabase,
    private val activity: ActivityLogger,
    private val backup: BackupManager,
) {
    val folders = db.folders().observeAll()
    val connections = db.connections().observeAll()

    suspend fun save(f: FolderEntity): Long = if (f.id == 0L) {
        db.folders().insert(f).also { activity.log(ActivityType.FOLDER_CHANGE, "Folder '${f.name}' created", folderId = it) }
    } else {
        db.folders().update(f.copy(updatedAt = System.currentTimeMillis()))
        activity.log(ActivityType.FOLDER_CHANGE, "Folder '${f.name}' updated", folderId = f.id); f.id
    }

    suspend fun delete(id: Long) {
        val f = db.folders().get(id) ?: return
        backup.deleteFolderTree(id)
        activity.log(ActivityType.FOLDER_CHANGE, "Folder '${f.name}' deleted (with subfolders and profiles)")
    }

    /** Deep copy: folder, subfolders, profiles and notes. */
    suspend fun duplicate(id: Long, newParent: Long? = null, rename: Boolean = true): Long {
        val f = db.folders().get(id) ?: return 0
        val nid = db.folders().insert(f.copy(id = 0, parentId = newParent ?: f.parentId, name = if (rename) "${f.name} (copy)" else f.name,
            favorite = false, createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()))
        db.connections().byFolder(id).forEach { db.connections().insert(it.copy(id = 0, folderId = nid, lastConnectedAt = null, lastStatus = "UNKNOWN")) }
        db.notes().byFolder(id).forEach { db.notes().insert(it.copy(id = 0, folderId = nid)) }
        db.folders().children(id).forEach { duplicate(it.id, nid, rename = false) }
        if (rename) activity.log(ActivityType.FOLDER_CHANGE, "Folder '${f.name}' duplicated", folderId = nid)
        return nid
    }

    suspend fun move(folderId: Long, newParent: Long?) {
        val f = db.folders().get(folderId) ?: return
        if (newParent == folderId) return
        // prevent cycles
        var p = newParent
        while (p != null) { if (p == folderId) return; p = db.folders().get(p)?.parentId }
        db.folders().update(f.copy(parentId = newParent, updatedAt = System.currentTimeMillis()))
        activity.log(ActivityType.FOLDER_CHANGE, "Folder '${f.name}' moved", folderId = folderId)
    }

    suspend fun toggleFavorite(f: FolderEntity) = db.folders().update(f.copy(favorite = !f.favorite))

    suspend fun saveConnection(c: ConnectionEntity): Long = if (c.id == 0L) {
        db.connections().insert(c).also { activity.log(ActivityType.FOLDER_CHANGE, "${c.type} profile '${c.name}' added", folderId = c.folderId, connectionId = it, connectionType = c.type) }
    } else {
        db.connections().update(c); activity.log(ActivityType.FOLDER_CHANGE, "${c.type} profile '${c.name}' updated", folderId = c.folderId, connectionId = c.id, connectionType = c.type); c.id
    }

    suspend fun deleteConnection(c: ConnectionEntity) {
        db.connections().delete(c.id)
        activity.log(ActivityType.FOLDER_CHANGE, "${c.type} profile '${c.name}' deleted", folderId = c.folderId, connectionType = c.type)
    }

    suspend fun duplicateConnection(c: ConnectionEntity) = db.connections().insert(c.copy(id = 0, name = "${c.name} (copy)", lastConnectedAt = null, lastStatus = "UNKNOWN"))

    suspend fun moveConnection(c: ConnectionEntity, folderId: Long) {
        db.connections().move(c.id, folderId)
        activity.log(ActivityType.FOLDER_CHANGE, "Moved '${c.name}' to another folder", folderId = folderId, connectionId = c.id, connectionType = c.type)
    }

    suspend fun toggleFavorite(c: ConnectionEntity) = db.connections().update(c.copy(favorite = !c.favorite))

    suspend fun saveNote(n: NoteEntity) = if (n.id == 0L) db.notes().insert(n) else { db.notes().update(n.copy(updatedAt = System.currentTimeMillis())); n.id }
    suspend fun deleteNote(id: Long) = db.notes().delete(id)

    suspend fun saveDiagnostic(d: DiagnosticEntity) = db.diagnostics().insert(d)
}
