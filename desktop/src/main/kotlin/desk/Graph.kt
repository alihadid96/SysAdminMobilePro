package desk

import android.content.Context
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.net.NetworkMonitor
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.KeystoreCrypto
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.AppFiles
import com.sysadminpro.mobile.core.util.AppPaths
import com.sysadminpro.mobile.feature.backup.BackupManager
import com.sysadminpro.mobile.feature.folders.FolderRepository
import com.sysadminpro.mobile.feature.network.NetTools
import com.sysadminpro.mobile.feature.network.WindowsIcmp
import com.sysadminpro.mobile.feature.reports.ReportBuilder
import com.sysadminpro.mobile.feature.security.SecurityEngine
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.feature.tunnels.TunnelManager
import desk.vnc.VncManager
import desk.files.TransferManager
import java.io.File

/** Manual dependency graph: the same managers as the Android app, wired to the Windows platform layer. */
object Graph {
    val context = Context()
    val crypto by lazy { KeystoreCrypto() }
    val db by lazy { AppDatabase(File(AppPaths.home, "data.db"), crypto) }
    val settings by lazy { AppSettings() }
    val activity by lazy { ActivityLogger(db.activity()) }
    val files by lazy { AppFiles() }
    val vault by lazy { VaultRepository(db.credentials(), crypto, settings, activity) }
    val network by lazy { NetworkMonitor() }
    val ssh by lazy { SshManager(context, db, vault, settings, activity, files, crypto, network) }
    val tunnels by lazy { TunnelManager(context, db, ssh, settings, activity, network) }
    val security by lazy { SecurityEngine(context, db, ssh, settings, activity, vault) }
    val backup by lazy { BackupManager(context, db, files, settings, activity, crypto) }
    val reports by lazy { ReportBuilder(db, files, settings, activity) }
    val folders by lazy { FolderRepository(db, activity, backup) }
    val vnc by lazy { VncManager(db, vault, settings, activity, network) }
    val transfers by lazy { TransferManager(db, ssh, settings, activity) }

    fun init() {
        if (AppPaths.isWindows) NetTools.icmp = WindowsIcmp
        tunnels // registers the auto-start hook on SSH connect
    }
}
