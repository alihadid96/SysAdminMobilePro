package desk.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Tool tabs (opened from the toolbar, the Tools menu or the sidebar). */
enum class Screen(val label: String, val icon: ImageVector) {
    NETWORK("Network tools", Icons.Default.NetworkCheck),
    DISCOVERY("Network discovery", Icons.Default.Radar),
    SNMP("SNMP toolkit", Icons.Default.SettingsEthernet),
    LLDP("LLDP neighbours", Icons.Default.Hub),
    TUNNELS("SSH tunnels", Icons.Default.SwapHoriz),
    FILES("SFTP browser", Icons.Default.FolderOpen),
    REPORTS("Reports", Icons.Default.Assessment),
    VAULT("Passwords", Icons.Default.Key),
    ACTIVITY("Activity log", Icons.Default.History),
    BACKUP("Backup & restore", Icons.Default.Backup),
    SETTINGS("Settings", Icons.Default.Settings),
}

/**
 * Open tabs, MobaXterm style: "home", "ssh:<id>", "vnc:<id>", "local:<id>" and "tool:<SCREEN>".
 */
object Tabs {
    const val HOME = "home"
    val open = MutableStateFlow(listOf(HOME))
    val active = MutableStateFlow(HOME)
    fun show(key: String) { open.update { if (key in it) it else it + key }; active.value = key }
    fun close(key: String) {
        val list = open.value
        val i = list.indexOf(key)
        if (i < 0) return
        val next = list - key
        open.value = next.ifEmpty { listOf(HOME) }
        if (active.value == key) active.value = next.getOrNull((i - 1).coerceAtLeast(0)) ?: HOME
    }
    fun cycle(back: Boolean) {
        val l = open.value; if (l.isEmpty()) return
        val i = l.indexOf(active.value)
        active.value = l[(i + if (back) l.size - 1 else 1).mod(l.size)]
    }
}

object Nav {
    val filesConnection = MutableStateFlow<Long?>(null)
    val tunnelConnection = MutableStateFlow<Long?>(null)
    val networkTool = MutableStateFlow<String?>(null)
    /** Session editor / folder editor requests (shown by the main window). */
    val editSession = MutableStateFlow<ConnectionEntity?>(null)
    val editFolder = MutableStateFlow<FolderEntity?>(null)
    val showAbout = MutableStateFlow(false)
    fun go(s: Screen) = Tabs.show("tool:${s.name}")
}
