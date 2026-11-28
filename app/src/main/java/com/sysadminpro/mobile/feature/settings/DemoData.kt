package com.sysadminpro.mobile.feature.settings

import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AssetEntity
import com.sysadminpro.mobile.core.db.AuthType
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.feature.backup.BackupManager
import javax.inject.Inject
import javax.inject.Singleton

/** Clearly-marked demo content (documentation IP ranges, flagged isDemo). Never mixed with real data. */
@Singleton
class DemoData @Inject constructor(private val db: AppDatabase, private val backup: BackupManager) {
    suspend fun load(): String {
        if (db.folders().all().any { it.isDemo }) return "Demo data is already loaded"
        val prod = db.folders().insert(FolderEntity(name = "DEMO Production", description = "Sample data — not real servers", color = 0xFFE11D48, tags = "demo,prod", isDemo = true))
        val dev = db.folders().insert(FolderEntity(name = "DEMO Development", description = "Sample data — not real servers", color = 0xFFA3E635, tags = "demo,dev", isDemo = true))
        fun ssh(f: Long, i: Int, net: String) = ConnectionEntity(folderId = f, type = ConnType.SSH, name = "SSH Server %02d".format(i), host = "$net.${10 + i}",
            port = 22, username = "admin", authType = AuthType.PASSWORD, os = "Ubuntu 24.04 LTS", environment = if (f == prod) "production" else "development", tags = "demo", isDemo = true)
        fun rdp(f: Long, i: Int, net: String) = ConnectionEntity(folderId = f, type = ConnType.RDP, name = "RDP Server %02d".format(i), host = "$net.${100 + i}",
            port = 3389, username = "Administrator", authType = AuthType.PASSWORD, os = "Windows Server 2022", environment = if (f == prod) "production" else "development", tags = "demo", isDemo = true)
        (1..10).forEach { db.connections().insert(ssh(prod, it, "192.0.2")) }
        (1..3).forEach { db.connections().insert(rdp(prod, it, "192.0.2")) }
        (1..5).forEach { db.connections().insert(ssh(dev, it, "198.51.100")) }
        (1..4).forEach { db.connections().insert(rdp(dev, it, "198.51.100")) }
        db.assets().insert(AssetEntity(folderId = prod, hostname = "demo-web01.example", ip = "192.0.2.11", os = "Ubuntu 24.04", owner = "Demo Owner",
            environment = "production", expectedPorts = "22,443", isDemo = true))
        return "Loaded DEMO Production (13 connections) and DEMO Development (9 connections). Addresses use RFC 5737 documentation ranges."
    }

    suspend fun remove(): String {
        val demo = db.folders().all().filter { it.isDemo }
        demo.forEach { backup.deleteFolderTree(it.id) }
        db.assets().all().filter { it.isDemo }.forEach { db.assets().delete(it.id) }
        return if (demo.isEmpty()) "No demo data found" else "Removed ${demo.size} demo folder(s)"
    }
}
