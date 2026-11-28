package com.sysadminpro.mobile.feature.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.BuildConfig
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.CredentialEntity
import com.sysadminpro.mobile.core.db.KnownHostEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.DeviceAuth
import com.sysadminpro.mobile.core.security.KeystoreCrypto
import com.sysadminpro.mobile.core.security.VaultLockedException
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ConfirmDialog
import com.sysadminpro.mobile.ui.components.Dropdown
import com.sysadminpro.mobile.ui.components.EmptyState
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.Pill
import com.sysadminpro.mobile.ui.components.ScrollColumn
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.SwitchRow
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import com.sysadminpro.mobile.ui.theme.Medium
import com.sysadminpro.mobile.ui.theme.Online
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    val settings: AppSettings, private val db: AppDatabase, val vault: VaultRepository, private val crypto: KeystoreCrypto, private val demo: DemoData,
) : ViewModel() {
    val knownHosts = db.knownHosts().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val credentials = vault.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val message = MutableStateFlow<String?>(null)
    fun deleteHost(k: KnownHostEntity) = viewModelScope.launch { db.knownHosts().delete(k) }
    fun loadDemo() = viewModelScope.launch { message.value = demo.load() }
    fun removeDemo() = viewModelScope.launch { message.value = demo.remove() }
    fun deviceSecure() = crypto.deviceSecure()
    fun saveCredential(c: CredentialEntity, secret: String?, passphrase: String?, done: (String?) -> Unit) = viewModelScope.launch {
        try {
            if (!vault.isUnlocked() && !vault.unlock()) throw VaultLockedException()
            vault.save(c, secret, passphrase); done(null)
        } catch (e: Exception) { done(if (e is VaultLockedException) "Vault is locked" else e.message) }
    }
    fun deleteCredential(id: Long) = viewModelScope.launch { vault.delete(id) }
    fun unlock() = viewModelScope.launch { vault.unlock() }
    suspend fun reveal(id: Long): String? = try { if (vault.isUnlocked() || vault.unlock()) vault.reveal(id).secret else null } catch (_: Exception) { null }
}

@Composable
fun SettingsScreen(vm: SettingsViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val s by vm.settings.state.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    var confirmDemo by remember { mutableStateOf(false) }
    Column {
        AppTopBar("Settings")
        ScrollColumn {
            SectionCard("Appearance") {
                Dropdown("Theme", listOf("dark", "light", "system"), s.theme, { it.replaceFirstChar { c -> c.uppercase() } }, { v -> vm.settings.update { it.copy(theme = v) } })
            }
            SectionCard("Security") {
                if (!vm.deviceSecure()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, null, tint = Medium); Spacer(Modifier.width(8.dp))
                    Text("No screen lock is set on this device. Set a PIN/biometric to enable hardware-enforced vault protection.", style = MaterialTheme.typography.bodySmall, color = Medium)
                }
                SwitchRow("App lock", "Require biometric / device PIN when opening the app", s.appLock) { v -> vm.settings.update { it.copy(appLock = v) } }
                SwitchRow("Lock vault when app goes to background", null, s.lockOnBackground) { v -> vm.settings.update { it.copy(lockOnBackground = v) } }
                Dropdown("Vault auto-lock", listOf(1, 5, 15, 30, 0), s.vaultAutoLockMin, { if (it == 0) "Never (until background)" else "$it min idle" }, { v -> vm.settings.update { it.copy(vaultAutoLockMin = v) } })
                Spacer(Modifier.height(8.dp))
                Dropdown("SSH idle session timeout", listOf(0, 10, 30, 60, 120), s.sessionTimeoutMin, { if (it == 0) "Never" else "$it min" }, { v -> vm.settings.update { it.copy(sessionTimeoutMin = v) } })
                Spacer(Modifier.height(8.dp))
                NavItem("Credential vault", "Passwords, private keys, RDP credentials, API tokens") { nav.navigate("vault") }
                NavItem("Known SSH hosts", "Trusted host-key fingerprints") { nav.navigate("knownhosts") }
            }
            SectionCard("RDP gateway (Apache Guacamole guacd)") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("RDP sessions are rendered through guacd, which uses FreeRDP. Run it on a trusted host reachable from this device, e.g.\n docker run -d -p 4822:4822 guacamole/guacd",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    var host by remember { mutableStateOf(s.gatewayHost) }
                    var port by remember { mutableStateOf(s.gatewayPort.toString()) }
                    Field(host, { host = it.trim(); vm.settings.update { st -> st.copy(gatewayHost = host) } }, "guacd host")
                    Field(port, { port = it.filter { c -> c.isDigit() }; vm.settings.update { st -> st.copy(gatewayPort = port.toIntOrNull() ?: 4822) } }, "guacd port", keyboard = KeyboardType.Number)
                    SwitchRow("TLS to gateway", "Requires guacd started with -C/-K certificate options", s.gatewayTls) { v -> vm.settings.update { it.copy(gatewayTls = v) } }
                }
            }
            SectionCard("Terminal") {
                Dropdown("Default font size", (10..22).toList(), s.termFontSize, { "$it sp" }, { v -> vm.settings.update { it.copy(termFontSize = v) } })
                Spacer(Modifier.height(8.dp))
                Dropdown("Default theme", com.sysadminpro.mobile.feature.terminal.TermThemes.all.map { it.name }, s.termTheme, { it }, { v -> vm.settings.update { it.copy(termTheme = v) } })
                Spacer(Modifier.height(8.dp))
                Dropdown("Scrollback lines", listOf(1000, 3000, 5000, 10000), s.scrollback, { "$it" }, { v -> vm.settings.update { it.copy(scrollback = v) } })
            }
            PowerSection(s, vm)
            SectionCard("Diagnostics & audit limits") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dropdown("Default ping count", listOf(4, 5, 10, 20, 50, 100), s.pingCount, { "$it" }, { v -> vm.settings.update { it.copy(pingCount = v) } })
                    Dropdown("Max ports per audit", listOf(100, 256, 1024, 4096), s.maxPortsPerAudit, { "$it" }, { v -> vm.settings.update { it.copy(maxPortsPerAudit = v) } })
                    Dropdown("Audit concurrency", listOf(4, 8, 16, 32), s.auditConcurrency, { "$it parallel" }, { v -> vm.settings.update { it.copy(auditConcurrency = v) } })
                    Dropdown("Re-run cooldown per target", listOf(30, 60, 300, 900), s.auditCooldownSec, { "$it s" }, { v -> vm.settings.update { it.copy(auditCooldownSec = v) } })
                    var dns by remember { mutableStateOf(s.dnsServer) }
                    Field(dns, { dns = it.trim(); vm.settings.update { st -> st.copy(dnsServer = dns) } }, "DNS server for tools (blank = system)")
                    SwitchRow("Background status checks", "TCP reachability of saved servers every 30 min", s.statusCheckEnabled) { v -> vm.settings.update { it.copy(statusCheckEnabled = v) } }
                }
            }
            SectionCard("Reports") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    var company by remember { mutableStateOf(s.companyName) }
                    var author by remember { mutableStateOf(s.reportAuthor) }
                    Field(company, { company = it; vm.settings.update { st -> st.copy(companyName = company) } }, "Company name")
                    Field(author, { author = it; vm.settings.update { st -> st.copy(reportAuthor = author) } }, "Default author")
                    NavItem("Saved reports", null) { nav.navigate("reports") }
                }
            }
            SectionCard("Data") {
                NavItem("Backup & restore", "Export/import folders as ZIP (optionally encrypted)") { nav.navigate(Routes.backup()) }
                NavItem("Activity log", null) { nav.navigate(Routes.activity()) }
                NavItem("Load demo data", "Adds a DEMO folder with sample profiles (marked as demo)") { confirmDemo = true }
                NavItem("Remove demo data", null) { vm.removeDemo() }
                msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
            }
            SectionCard("About") {
                Text("SysAdmin Mobile Pro ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
                Text("SSH: SSHJ · RDP: Apache Guacamole guacd + guacamole-common-js (Apache 2.0) · Encrypted storage: SQLCipher + Android Keystore",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Use only against infrastructure you are authorized to manage or test.", style = MaterialTheme.typography.bodySmall, color = Medium)
            }
            Spacer(Modifier.height(60.dp))
        }
    }
    if (confirmDemo) ConfirmDialog("Load demo data?", "Creates folders 'DEMO Production' and 'DEMO Development' with sample (non-working) server profiles, all clearly marked DEMO.",
        "Load", false, { vm.loadDemo() }, { confirmDemo = false })
}

@Composable
private fun NavItem(title: String, sub: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}

@Composable
fun VaultScreen(vm: SettingsViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val creds by vm.credentials.collectAsStateWithLifecycle()
    val unlocked by vm.vault.unlocked.collectAsStateWithLifecycle()
    var edit by remember { mutableStateOf<CredentialEntity?>(null) }
    var del by remember { mutableStateOf<CredentialEntity?>(null) }
    var revealed by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }
    Scaffold(
        topBar = { AppTopBar("Credential vault", if (unlocked) "Unlocked" else "Locked", onBack = { nav.popBackStack() }) {
            IconButton(onClick = { if (unlocked) vm.vault.lock() else vm.unlock() }) { Icon(if (unlocked) Icons.Filled.LockOpen else Icons.Filled.Lock, "Lock") }
        } },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { edit = CredentialEntity(name = "", type = "PASSWORD") }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add") }) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(if (vm.vault.hardwareBound()) "Secrets are AES-256-GCM encrypted with a hardware-backed Android Keystore key that requires biometric/PIN authentication."
                    else "Secrets are AES-256-GCM encrypted with an Android Keystore key. Set a device screen lock for hardware-enforced unlock.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (creds.isEmpty()) item { EmptyState(Icons.Filled.Key, "Vault is empty", "Store SSH passwords, private keys, RDP credentials and API tokens. Name an API token 'NVD' to use it for CVE lookups.") }
            items(creds, key = { it.id }) { c ->
                val due = c.rotateDays > 0 && System.currentTimeMillis() - c.lastRotatedAt > c.rotateDays * 86_400_000L
                Card(Modifier.fillMaxWidth().clickable { edit = c }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Key, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(c.name, style = MaterialTheme.typography.titleSmall); Spacer(Modifier.width(8.dp)); Pill(c.type.replace('_', ' '))
                            }
                            Text(listOfNotNull(c.username.takeIf { it.isNotBlank() }, "rotated ${Fmt.ago(c.lastRotatedAt)}", c.lastUsedAt?.let { "used ${Fmt.ago(it)}" }).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (due) Text("Rotation due (every ${c.rotateDays} days)", style = MaterialTheme.typography.labelSmall, color = Medium)
                        }
                        TextButton(onClick = { scope.launch { vm.reveal(c.id)?.let { revealed = c.name to it } } }) { Text("Reveal") }
                        IconButton(onClick = { del = c }) { Icon(Icons.Filled.Delete, "Delete") }
                    }
                }
            }
        }
    }
    edit?.let { c -> CredentialDialog(c, vm) { edit = null } }
    del?.let { c -> ConfirmDialog("Delete '${c.name}'?", "Profiles using it will prompt for a password or fail until re-linked.", "Delete", true, { vm.deleteCredential(c.id) }, { del = null }) }
    revealed?.let { (n, v) ->
        AlertDialog(onDismissRequest = { revealed = null }, title = { Text(n) },
            text = { Text(v, fontFamily = FontFamily.Monospace, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { revealed = null }) { Text("Hide") } })
    }
}

@Composable
private fun CredentialDialog(c: CredentialEntity, vm: SettingsViewModel, onDone: () -> Unit) {
    var name by remember { mutableStateOf(c.name) }
    var type by remember { mutableStateOf(c.type) }
    var user by remember { mutableStateOf(c.username) }
    var secret by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var rotate by remember { mutableStateOf(c.rotateDays) }
    var requireAuth by remember { mutableStateOf(c.requireAuth) }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDone, title = { Text(if (c.id == 0L) "New credential" else "Edit ${c.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Field(name, { name = it }, "Name")
                Dropdown("Type", listOf("PASSWORD", "PRIVATE_KEY", "RDP", "API_TOKEN"), type, { it.replace('_', ' ') }, { type = it })
                if (type != "API_TOKEN") Field(user, { user = it }, "Username")
                if (type == "PRIVATE_KEY") {
                    Field(secret, { secret = it }, if (c.id == 0L) "Private key" else "New private key (blank = keep)", singleLine = false, minLines = 4)
                    Field(pass, { pass = it }, "Key passphrase", secret = true)
                } else Field(secret, { secret = it }, if (c.id == 0L) "Secret" else "New secret (blank = keep)", secret = true)
                Dropdown("Rotation reminder", listOf(0, 30, 60, 90, 180, 365), rotate, { if (it == 0) "Off" else "Every $it days" }, { rotate = it })
                SwitchRow("Require vault unlock to use", null, requireAuth) { requireAuth = it }
                ErrorText(err)
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank() && (c.id != 0L || secret.isNotEmpty()), onClick = {
            vm.saveCredential(c.copy(name = name.trim(), type = type, username = user.trim(), rotateDays = rotate, requireAuth = requireAuth),
                secret.takeIf { it.isNotEmpty() }, if (type == "PRIVATE_KEY" && secret.isNotEmpty()) pass else null) { e -> if (e == null) onDone() else err = e }
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } })
}

@Composable
fun KnownHostsScreen(vm: SettingsViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val hosts by vm.knownHosts.collectAsStateWithLifecycle()
    Column {
        AppTopBar("Known SSH hosts", "${hosts.size} trusted keys", onBack = { nav.popBackStack() })
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hosts.isEmpty()) item { EmptyState(Icons.Filled.Key, "No trusted hosts", "Host keys are saved after you verify them on first connection.") }
            items(hosts, key = { "${it.host}:${it.port}" }) { h ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${h.host}:${h.port}", style = MaterialTheme.typography.titleSmall)
                            Text(h.keyType, style = MaterialTheme.typography.labelSmall, color = Online)
                            Text(h.fingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            Text("Trusted ${Fmt.dateTime(h.addedAt)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { vm.deleteHost(h) }) { Icon(Icons.Filled.Delete, "Remove") }
                    }
                }
            }
        }
    }
}


@Composable
private fun PowerSection(s: com.sysadminpro.mobile.core.prefs.Settings, vm: SettingsViewModel) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    var unrestricted by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    var notifOk by remember { mutableStateOf(android.os.Build.VERSION.SDK_INT < 33 ||
        androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
    val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { notifOk = it }
    androidx.compose.runtime.LaunchedEffect(Unit) { unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName) }
    SectionCard("Connections & power") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SwitchRow("Keep screen awake", "While an SSH, Mosh, Telnet, VNC or RDP session is open on screen. Released when you leave the session.", s.keepScreenOn) { v -> vm.settings.update { it.copy(keepScreenOn = v) } }
            SwitchRow("Keep connections alive in background", "Hold a CPU wake lock while sessions, tunnels or transfers are active (uses more battery).", s.keepConnectionsAlive) { v -> vm.settings.update { it.copy(keepConnectionsAlive = v) } }
            SwitchRow("Automatic reconnection", "Reconnect dropped SSH, Telnet, VNC sessions and tunnels when the network returns", s.autoReconnect) { v -> vm.settings.update { it.copy(autoReconnect = v) } }
            if (s.autoReconnect) Dropdown("Reconnect attempts", listOf(3, 5, 10, 20), s.reconnectAttempts, { "$it attempts" }, { v -> vm.settings.update { it.copy(reconnectAttempts = v) } })
            SwitchRow("Background transfer notifications", "Progress and completion/failure notices for SFTP transfers", s.transferNotifications) { v -> vm.settings.update { it.copy(transferNotifications = v) } }
            SwitchRow("Interruption alerts", "Notify when a session or tunnel drops while the app is in the background", s.interruptionAlerts) { v -> vm.settings.update { it.copy(interruptionAlerts = v) } }
            SwitchRow("VNC clipboard sync", "Copy text cut on the remote desktop to this device", s.vncClipboardSync) { v -> vm.settings.update { it.copy(vncClipboardSync = v) } }
            if (!notifOk) androidx.compose.material3.OutlinedButton(onClick = { notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow notifications") }
            Text(if (unrestricted) "Battery optimization: unrestricted — background sessions are least likely to be stopped."
                else "Battery optimization is on. Android may pause background sessions after a while; Mosh resumes automatically, others can auto-reconnect.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!unrestricted) androidx.compose.material3.OutlinedButton(onClick = {
                try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {}
            }) { Text("Battery optimization settings…") }
        }
    }
}
