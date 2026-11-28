package com.sysadminpro.mobile.core.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.sysadminpro.mobile.core.security.KeystoreCrypto
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        FolderEntity::class, ConnectionEntity::class, CredentialEntity::class, KnownHostEntity::class,
        DiagnosticEntity::class, AssetEntity::class, AssessmentEntity::class, FindingEntity::class,
        ReportEntity::class, NoteEntity::class, TerminalLogEntity::class, CommandHistoryEntity::class,
        ActivityEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun folders(): FolderDao
    abstract fun connections(): ConnectionDao
    abstract fun credentials(): CredentialDao
    abstract fun knownHosts(): KnownHostDao
    abstract fun diagnostics(): DiagnosticDao
    abstract fun assets(): AssetDao
    abstract fun assessments(): AssessmentDao
    abstract fun findings(): FindingDao
    abstract fun reports(): ReportDao
    abstract fun notes(): NoteDao
    abstract fun terminalLogs(): TerminalLogDao
    abstract fun commandHistory(): CommandHistoryDao
    abstract fun activity(): ActivityDao

    companion object {
        /** Opens the SQLCipher-encrypted database. The passphrase is random and wrapped by an Android Keystore key. */
        fun create(context: Context, crypto: KeystoreCrypto): AppDatabase {
            System.loadLibrary("sqlcipher")
            val passphrase = crypto.databasePassphrase()
            return Room.databaseBuilder(context, AppDatabase::class.java, "sysadmin_pro.db")
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .build()
        }
    }
}
