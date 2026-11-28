package com.sysadminpro.mobile.core.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    suspend fun all(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE id = :id")
    fun observe(id: Long): Flow<FolderEntity?>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun get(id: Long): FolderEntity?

    @Query("SELECT * FROM folders WHERE parentId = :parentId")
    suspend fun children(parentId: Long): List<FolderEntity>

    @Insert suspend fun insert(f: FolderEntity): Long
    @Update suspend fun update(f: FolderEntity)
    @Query("DELETE FROM folders WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface ConnectionDao {
    @Query("SELECT * FROM connections ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<ConnectionEntity>>

    @Query("SELECT * FROM connections")
    suspend fun all(): List<ConnectionEntity>

    @Query("SELECT * FROM connections WHERE folderId = :folderId ORDER BY name COLLATE NOCASE")
    fun observeByFolder(folderId: Long): Flow<List<ConnectionEntity>>

    @Query("SELECT * FROM connections WHERE folderId = :folderId")
    suspend fun byFolder(folderId: Long): List<ConnectionEntity>

    @Query("SELECT * FROM connections WHERE id = :id")
    suspend fun get(id: Long): ConnectionEntity?

    @Query("SELECT * FROM connections WHERE id = :id")
    fun observe(id: Long): Flow<ConnectionEntity?>

    @Query("SELECT * FROM connections WHERE credentialId = :credId")
    suspend fun byCredential(credId: Long): List<ConnectionEntity>

    @Insert suspend fun insert(c: ConnectionEntity): Long
    @Update suspend fun update(c: ConnectionEntity)
    @Query("DELETE FROM connections WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM connections WHERE folderId = :folderId") suspend fun deleteByFolder(folderId: Long)

    @Query("UPDATE connections SET lastStatus = :status, lastCheckedAt = :at, lastLatencyMs = :latency WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, at: Long, latency: Long?)

    @Query("UPDATE connections SET lastConnectedAt = :at WHERE id = :id")
    suspend fun markConnected(id: Long, at: Long)

    @Query("UPDATE connections SET folderId = :folderId WHERE id = :id")
    suspend fun move(id: Long, folderId: Long)
}

@Dao
interface CredentialDao {
    @Query("SELECT * FROM credentials ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<CredentialEntity>>
    @Query("SELECT * FROM credentials") suspend fun all(): List<CredentialEntity>
    @Query("SELECT * FROM credentials WHERE id = :id") suspend fun get(id: Long): CredentialEntity?
    @Insert suspend fun insert(c: CredentialEntity): Long
    @Update suspend fun update(c: CredentialEntity)
    @Query("DELETE FROM credentials WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE credentials SET lastUsedAt = :at WHERE id = :id") suspend fun markUsed(id: Long, at: Long)
}

@Dao
interface KnownHostDao {
    @Query("SELECT * FROM known_hosts ORDER BY host")
    fun observeAll(): Flow<List<KnownHostEntity>>
    @Query("SELECT * FROM known_hosts WHERE host = :host AND port = :port")
    suspend fun get(host: String, port: Int): KnownHostEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(k: KnownHostEntity)
    @Delete suspend fun delete(k: KnownHostEntity)
}

@Dao
interface DiagnosticDao {
    @Query("SELECT * FROM diagnostics ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<DiagnosticEntity>>
    @Query("SELECT * FROM diagnostics WHERE folderId = :folderId ORDER BY createdAt DESC")
    fun observeByFolder(folderId: Long): Flow<List<DiagnosticEntity>>
    @Query("SELECT * FROM diagnostics WHERE folderId = :folderId ORDER BY createdAt DESC")
    suspend fun byFolder(folderId: Long): List<DiagnosticEntity>
    @Query("SELECT * FROM diagnostics ORDER BY createdAt DESC")
    suspend fun all(): List<DiagnosticEntity>
    @Query("SELECT * FROM diagnostics WHERE id = :id") suspend fun get(id: Long): DiagnosticEntity?
    @Query("SELECT * FROM diagnostics WHERE connectionId = :cid ORDER BY createdAt DESC")
    suspend fun byConnection(cid: Long): List<DiagnosticEntity>
    @Insert suspend fun insert(d: DiagnosticEntity): Long
    @Query("DELETE FROM diagnostics WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM diagnostics WHERE folderId = :folderId") suspend fun deleteByFolder(folderId: Long)
}

@Dao
interface AssetDao {
    @Query("SELECT * FROM assets ORDER BY hostname COLLATE NOCASE")
    fun observeAll(): Flow<List<AssetEntity>>
    @Query("SELECT * FROM assets") suspend fun all(): List<AssetEntity>
    @Query("SELECT * FROM assets WHERE folderId = :folderId") suspend fun byFolder(folderId: Long): List<AssetEntity>
    @Query("SELECT * FROM assets WHERE id = :id") suspend fun get(id: Long): AssetEntity?
    @Query("SELECT * FROM assets WHERE hostname = :h OR ip = :h LIMIT 1") suspend fun findByHost(h: String): AssetEntity?
    @Insert suspend fun insert(a: AssetEntity): Long
    @Update suspend fun update(a: AssetEntity)
    @Query("DELETE FROM assets WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface AssessmentDao {
    @Query("SELECT * FROM assessments ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<AssessmentEntity>>
    @Query("SELECT * FROM assessments ORDER BY createdAt DESC") suspend fun all(): List<AssessmentEntity>
    @Query("SELECT * FROM assessments WHERE folderId = :folderId ORDER BY createdAt DESC")
    fun observeByFolder(folderId: Long): Flow<List<AssessmentEntity>>
    @Query("SELECT * FROM assessments WHERE folderId = :folderId ORDER BY createdAt DESC")
    suspend fun byFolder(folderId: Long): List<AssessmentEntity>
    @Query("SELECT * FROM assessments WHERE id = :id") suspend fun get(id: Long): AssessmentEntity?
    @Insert suspend fun insert(a: AssessmentEntity): Long
    @Query("DELETE FROM assessments WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface FindingDao {
    @Query("SELECT * FROM findings ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<FindingEntity>>
    @Query("SELECT * FROM findings ORDER BY createdAt DESC") suspend fun all(): List<FindingEntity>
    @Query("SELECT * FROM findings WHERE folderId = :folderId ORDER BY createdAt DESC")
    fun observeByFolder(folderId: Long): Flow<List<FindingEntity>>
    @Query("SELECT * FROM findings WHERE folderId = :folderId") suspend fun byFolder(folderId: Long): List<FindingEntity>
    @Query("SELECT * FROM findings WHERE assessmentId = :aid") suspend fun byAssessment(aid: Long): List<FindingEntity>
    @Query("SELECT * FROM findings WHERE id = :id") suspend fun get(id: Long): FindingEntity?
    @Insert suspend fun insert(f: FindingEntity): Long
    @Insert suspend fun insertAll(f: List<FindingEntity>)
    @Update suspend fun update(f: FindingEntity)
    @Query("DELETE FROM findings WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface ReportDao {
    @Query("SELECT * FROM reports ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ReportEntity>>
    @Query("SELECT * FROM reports WHERE folderId = :folderId ORDER BY createdAt DESC")
    fun observeByFolder(folderId: Long): Flow<List<ReportEntity>>
    @Query("SELECT * FROM reports WHERE folderId = :folderId") suspend fun byFolder(folderId: Long): List<ReportEntity>
    @Insert suspend fun insert(r: ReportEntity): Long
    @Query("DELETE FROM reports WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes WHERE folderId = :folderId ORDER BY updatedAt DESC")
    fun observeByFolder(folderId: Long): Flow<List<NoteEntity>>
    @Query("SELECT * FROM notes WHERE folderId = :folderId") suspend fun byFolder(folderId: Long): List<NoteEntity>
    @Insert suspend fun insert(n: NoteEntity): Long
    @Update suspend fun update(n: NoteEntity)
    @Query("DELETE FROM notes WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface TerminalLogDao {
    @Query("SELECT * FROM terminal_logs ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<TerminalLogEntity>>
    @Query("SELECT * FROM terminal_logs WHERE folderId = :folderId ORDER BY startedAt DESC")
    fun observeByFolder(folderId: Long): Flow<List<TerminalLogEntity>>
    @Query("SELECT * FROM terminal_logs WHERE folderId = :folderId") suspend fun byFolder(folderId: Long): List<TerminalLogEntity>
    @Query("SELECT * FROM terminal_logs WHERE connectionId = :cid") suspend fun byConnection(cid: Long): List<TerminalLogEntity>
    @Insert suspend fun insert(t: TerminalLogEntity): Long
    @Query("DELETE FROM terminal_logs WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface CommandHistoryDao {
    @Query("SELECT * FROM command_history WHERE connectionId = :cid ORDER BY createdAt DESC LIMIT 200")
    suspend fun recent(cid: Long): List<CommandHistoryEntity>
    @Insert suspend fun insert(c: CommandHistoryEntity)
    @Query("DELETE FROM command_history WHERE connectionId = :cid") suspend fun clear(cid: Long)
}

@Dao
interface ActivityDao {
    @Query("SELECT * FROM activity ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ActivityEntity>>
    @Query("SELECT * FROM activity WHERE timestamp >= :since ORDER BY timestamp DESC LIMIT 2000")
    fun observeSince(since: Long): Flow<List<ActivityEntity>>
    @Query("SELECT * FROM activity WHERE folderId = :folderId ORDER BY timestamp DESC LIMIT 500")
    fun observeByFolder(folderId: Long): Flow<List<ActivityEntity>>
    @Query("SELECT * FROM activity WHERE folderId = :folderId ORDER BY timestamp DESC")
    suspend fun byFolder(folderId: Long): List<ActivityEntity>
    @Query("SELECT * FROM activity WHERE connectionId = :cid ORDER BY timestamp DESC")
    suspend fun byConnection(cid: Long): List<ActivityEntity>
    @Insert suspend fun insert(a: ActivityEntity)
    @Query("DELETE FROM activity WHERE timestamp < :before") suspend fun prune(before: Long)
}
