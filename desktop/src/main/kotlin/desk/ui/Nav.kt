package desk.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.flow.MutableStateFlow

enum class Screen(val label: String, val icon: ImageVector) {
    DASHBOARD("Dashboard", Icons.Default.Dashboard),
    CONNECTIONS("Connections", Icons.Default.Dns),
    SESSIONS("Sessions", Icons.Default.Terminal),
    FILES("Files (SFTP)", Icons.Default.FolderOpen),
    TUNNELS("Tunnels", Icons.Default.SwapHoriz),
    NETWORK("Network tools", Icons.Default.NetworkCheck),
    SECURITY("Security", Icons.Default.Security),
    REPORTS("Reports", Icons.Default.Assessment),
    BACKUP("Backup", Icons.Default.Backup),
    VAULT("Vault", Icons.Default.Key),
    ACTIVITY("Activity", Icons.Default.History),
    SETTINGS("Settings", Icons.Default.Settings),
}

object Nav {
    val screen = MutableStateFlow(Screen.DASHBOARD)
    val activeSession = MutableStateFlow<String?>(null)
    val filesConnection = MutableStateFlow<Long?>(null)
    val tunnelConnection = MutableStateFlow<Long?>(null)
    fun go(s: Screen) { screen.value = s }
}
