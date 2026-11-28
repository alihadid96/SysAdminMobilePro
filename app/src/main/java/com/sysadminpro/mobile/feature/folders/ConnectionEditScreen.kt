package com.sysadminpro.mobile.feature.folders

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AuthType
import com.sysadminpro.mobile.core.db.ConnExtras
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.proto.mosh.MoshBootstrap
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.CredentialEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.VaultLockedException
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.Dropdown
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.SwitchRow
import com.sysadminpro.mobile.ui.nav.LocalNav
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectionEditViewModel @Inject constructor(
    private val db: AppDatabase, private val repo: FolderRepository, private val vault: VaultRepository, val settings: AppSettings,
) : ViewModel() {
    val credentials = vault.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val folders = db.folders().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    suspend fun load(id: Long) = db.connections().get(id)

    /** Saves the profile; if [newSecret] is given it is stored in the vault first (never on the profile). */
    suspend fun save(c: ConnectionEntity, newSecret: String?, newPassphrase: String?, credName: String): Result<Long> = try {
        var conn = c
        if (!newSecret.isNullOrEmpty()) {
            if (!vault.isUnlocked() && !vault.unlock()) throw VaultLockedException()
            val type = when { c.authType == AuthType.KEY && c.type in listOf(ConnType.SSH, ConnType.MOSH) -> "PRIVATE_KEY"; c.type == ConnType.RDP -> "RDP"; else -> "PASSWORD" }
            val id = vault.save(CredentialEntity(name = credName.ifBlank { "${c.name} credential" }, type = type, username = c.username), newSecret, newPassphrase ?: "")
            conn = conn.copy(credentialId = id)
        }
        Result.success(repo.saveConnection(conn))
    } catch (e: Exception) { Result.failure(e) }
}

private fun readText(context: Context, uri: Uri): String = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ConnectionEditScreen(folderId: Long, type: String, id: Long, vm: ConnectionEditViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val creds by vm.credentials.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val defaults = vm.settings.value
    var c by remember { mutableStateOf(ConnectionEntity(folderId = folderId, type = type, name = "", host = "", port = ConnType.defaultPort(type),
        termFontSize = defaults.termFontSize, termTheme = defaults.termTheme)) }
    var ex by remember { mutableStateOf(ConnExtras()) }
    var loaded by remember { mutableStateOf(id == 0L) }
    var portText by remember { mutableStateOf(c.port.toString()) }
    var secret by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var credName by remember { mutableStateOf("") }
    var credMode by remember { mutableStateOf("prompt") } // prompt | vault | new
    var error by remember { mutableStateOf<String?>(null) }
    var widthText by remember { mutableStateOf("") }
    var heightText by remember { mutableStateOf("") }

    LaunchedEffect(id) {
        if (id != 0L) vm.load(id)?.let {
            c = it; ex = ConnExtras.of(it); portText = it.port.toString(); credMode = if (it.credentialId != null) "vault" else "prompt"
            widthText = if (it.rdpWidth > 0) it.rdpWidth.toString() else ""; heightText = if (it.rdpHeight > 0) it.rdpHeight.toString() else ""
            loaded = true
        }
    }
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) secret = readText(ctx, uri) }

    val isSsh = c.type == ConnType.SSH || c.type == ConnType.MOSH
    val isShell = c.type in ConnType.SHELL
    val credType = when { isSsh && c.authType == AuthType.KEY -> "PRIVATE_KEY"; isSsh || c.type == ConnType.VNC -> "PASSWORD"; else -> "RDP" }
    val matchingCreds = creds.filter { it.type == credType || (credType == "RDP" && it.type == "PASSWORD") || (credType == "PASSWORD" && it.type == "RDP") }

    Scaffold(topBar = { AppTopBar(if (id == 0L) "New ${ConnType.label(c.type)} connection" else "Edit ${c.name}", onBack = { nav.popBackStack() }) }) { pad ->
        if (!loaded) return@Scaffold
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Server") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (id == 0L) Dropdown("Protocol", ConnType.ALL, c.type, { t ->
                        when (t) { ConnType.SSH -> "SSH — secure shell"; ConnType.MOSH -> "Mosh — mobile shell (UDP, roaming)"; ConnType.TELNET -> "Telnet — unencrypted"
                            ConnType.RDP -> "RDP — Windows Remote Desktop"; else -> "VNC — remote framebuffer" }
                    }, { t -> c = c.copy(type = t, authType = if (t == ConnType.TELNET || t == ConnType.VNC) AuthType.PASSWORD else c.authType); portText = ConnType.defaultPort(t).toString() })
                    Field(c.name, { c = c.copy(name = it) }, "Display name")
                    Field(c.host, { c = c.copy(host = it.trim()) }, "Hostname, IPv4 or IPv6", keyboard = KeyboardType.Uri)
                    Field(portText, { portText = it.filter { ch -> ch.isDigit() }.take(5) }, "Port", keyboard = KeyboardType.Number)
                    if (c.type != ConnType.VNC && c.type != ConnType.TELNET) Field(c.username, { c = c.copy(username = it.trim()) }, "Username")
                    if (c.type == ConnType.RDP) Field(c.domain, { c = c.copy(domain = it.trim()) }, "Domain (optional)")
                    Dropdown("Folder", folders, folders.firstOrNull { it.id == c.folderId } ?: folders.firstOrNull(), { it?.name ?: "" }, { f: FolderEntity? -> if (f != null) c = c.copy(folderId = f.id) })
                }
            }
            if (c.type == ConnType.TELNET) SectionCard("Security") {
                Text("Telnet sends everything, including your login, unencrypted. Log in interactively in the terminal; prefer SSH whenever the device supports it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            } else SectionCard("Authentication") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (c.type == ConnType.MOSH) Text("Mosh signs in with SSH to start mosh-server, then continues over encrypted UDP.", style = MaterialTheme.typography.bodySmall)
                    if (c.type == ConnType.VNC) Text("VNC password (leave on \"ask\" for servers without a password).", style = MaterialTheme.typography.bodySmall)
                    if (isSsh) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            listOf(AuthType.PASSWORD to "Password", AuthType.KEY to "Private key").forEachIndexed { i, (k, l) ->
                                SegmentedButton(selected = c.authType == k, onClick = { c = c.copy(authType = k, credentialId = null); if (k == AuthType.KEY) credMode = "new" },
                                    shape = SegmentedButtonDefaults.itemShape(i, 2)) { Text(l) }
                            }
                        }
                    }
                    val modes = if (c.authType == AuthType.KEY) listOf("vault", "new") else listOf("prompt", "vault", "new")
                    Dropdown("Credential", modes, if (credMode in modes) credMode else modes.first(), {
                        when (it) { "prompt" -> "Ask for password at each connect"; "vault" -> "Use credential from vault"; else -> "Store new credential in vault" }
                    }, { credMode = it; if (it != "vault") c = c.copy(credentialId = null) })
                    when (credMode) {
                        "vault" -> {
                            if (matchingCreds.isEmpty()) Text("No matching credentials in the vault yet.", style = MaterialTheme.typography.bodySmall)
                            else Dropdown("Vault credential", matchingCreds, matchingCreds.firstOrNull { it.id == c.credentialId },
                                { it?.let { cr -> "${cr.name} (${cr.username.ifBlank { cr.type }})" } ?: "Select…" }, { cr: CredentialEntity? -> c = c.copy(credentialId = cr?.id) })
                        }
                        "new" -> {
                            Field(credName, { credName = it }, "Credential name", supporting = "Reusable across profiles")
                            if (c.authType == AuthType.KEY) {
                                Field(secret, { secret = it }, "Private key (OpenSSH / PEM / PuTTY)", singleLine = false, minLines = 4)
                                OutlinedButton(onClick = { keyPicker.launch(arrayOf("*/*")) }) { Text("Import key file…") }
                                Field(passphrase, { passphrase = it }, "Key passphrase (if encrypted)", secret = true)
                            } else {
                                Field(secret, { secret = it }, "Password", secret = true)
                            }
                            Text("Secrets are encrypted with the Android Keystore and never stored on the profile or exported.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        else -> Text("You will be asked for the password each time. Nothing is stored.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (c.type == ConnType.MOSH) SectionCard("Mosh") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(ex.moshCommand, { ex = ex.copy(moshCommand = it) }, "Server command (blank = default)", singleLine = false,
                        supporting = "Default: ${MoshBootstrap.DEFAULT_COMMAND.take(60)}…")
                    Field(ex.moshPorts, { ex = ex.copy(moshPorts = it.filter { ch -> ch.isDigit() || ch == ':' }) }, "UDP port range (e.g. 60000:60010)",
                        supporting = "Open these UDP ports in the server firewall")
                }
            }
            if (c.type == ConnType.TELNET) SectionCard("Telnet") {
                Field(ex.telnetTermType, { ex = ex.copy(telnetTermType = it.trim().uppercase()) }, "Terminal type (TTYPE)")
            }
            if (c.type == ConnType.VNC) SectionCard("VNC display") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dropdown("Scaling", listOf("fit", "fill", "1:1"), ex.vncScale, { when (it) { "fit" -> "Fit to screen"; "fill" -> "Fill screen"; else -> "1:1 pixels" } }, { ex = ex.copy(vncScale = it) })
                    SwitchRow("View only", "Do not send keyboard or mouse input", ex.vncViewOnly) { ex = ex.copy(vncViewOnly = it) }
                    SwitchRow("Shared session", "Allow other viewers to stay connected", ex.vncShared) { ex = ex.copy(vncShared = it) }
                    Field(c.timeoutSec.toString(), { c = c.copy(timeoutSec = it.toIntOrNull()?.coerceIn(3, 120) ?: 15) }, "Timeout (s)", keyboard = KeyboardType.Number)
                }
            }
            if (c.type != ConnType.RDP) SectionCard("Reconnection") {
                SwitchRow("Auto-reconnect", "Reconnect automatically if this connection drops (also enabled globally in Settings)", ex.autoReconnect) { ex = ex.copy(autoReconnect = it) }
            }
            if (isShell) SectionCard("Terminal & session") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row {
                        Field(c.timeoutSec.toString(), { c = c.copy(timeoutSec = it.toIntOrNull()?.coerceIn(3, 120) ?: 15) }, "Timeout (s)", Modifier.weight(1f), keyboard = KeyboardType.Number)
                        Spacer(Modifier.width(8.dp))
                        Field(c.keepAliveSec.toString(), { c = c.copy(keepAliveSec = it.toIntOrNull()?.coerceIn(0, 600) ?: 30) }, "Keep-alive (s)", Modifier.weight(1f), keyboard = KeyboardType.Number)
                    }
                    Row {
                        Field(c.termFontSize.toString(), { c = c.copy(termFontSize = it.toIntOrNull()?.coerceIn(7, 32) ?: 14) }, "Font size", Modifier.weight(1f), keyboard = KeyboardType.Number)
                        Spacer(Modifier.width(8.dp))
                        Dropdown("Theme", com.sysadminpro.mobile.feature.terminal.TermThemes.all.map { it.name }, c.termTheme, { it }, { c = c.copy(termTheme = it) }, Modifier.weight(1f))
                    }
                    SwitchRow("Session logging", "Save encrypted terminal output when the session ends", c.loggingEnabled) { c = c.copy(loggingEnabled = it) }
                }
            }
            if (c.type == ConnType.RDP) SectionCard("Remote desktop") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row {
                        Field(widthText, { widthText = it.filter { ch -> ch.isDigit() } }, "Width (blank = fit)", Modifier.weight(1f), keyboard = KeyboardType.Number)
                        Spacer(Modifier.width(8.dp))
                        Field(heightText, { heightText = it.filter { ch -> ch.isDigit() } }, "Height", Modifier.weight(1f), keyboard = KeyboardType.Number)
                    }
                    Dropdown("Security mode", listOf("any", "nla", "nla-ext", "tls", "rdp"), c.rdpSecurity, { it.uppercase() }, { c = c.copy(rdpSecurity = it) })
                    Dropdown("Color depth", listOf(8, 16, 24, 32), c.rdpColorDepth, { "$it-bit" }, { c = c.copy(rdpColorDepth = it) })
                    SwitchRow("Ignore server certificate", "Only for lab hosts with self-signed certificates", c.rdpIgnoreCert) { c = c.copy(rdpIgnoreCert = it) }
                    Text("Gateway override (blank = Settings default: ${defaults.gatewayHost.ifBlank { "not set" }}:${defaults.gatewayPort})", style = MaterialTheme.typography.bodySmall)
                    Row {
                        Field(c.gatewayHost, { c = c.copy(gatewayHost = it.trim()) }, "guacd host", Modifier.weight(2f))
                        Spacer(Modifier.width(8.dp))
                        Field(c.gatewayPort.toString(), { c = c.copy(gatewayPort = it.toIntOrNull() ?: 4822) }, "Port", Modifier.weight(1f), keyboard = KeyboardType.Number)
                    }
                    SwitchRow("Gateway TLS", "Connect to guacd over TLS", c.gatewayTls) { c = c.copy(gatewayTls = it) }
                }
            }
            SectionCard("Metadata") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(c.os, { c = c.copy(os = it) }, "Operating system")
                    Field(c.environment, { c = c.copy(environment = it) }, "Environment (prod, staging, dev…)")
                    Field(c.tags, { c = c.copy(tags = it) }, "Tags (comma separated)")
                    Field(c.notes, { c = c.copy(notes = it) }, "Notes", singleLine = false, minLines = 2)
                }
            }
            ErrorText(error)
            Button(modifier = Modifier.fillMaxWidth(), onClick = {
                val port = portText.toIntOrNull()
                error = when {
                    c.name.isBlank() -> "Name is required"
                    Fmt.cleanHost(c.host).isBlank() -> "Host is required"
                    port == null || port !in 1..65535 -> "Port must be 1–65535"
                    credMode == "vault" && c.credentialId == null -> "Select a vault credential"
                    credMode == "new" && secret.isBlank() -> "Enter the secret to store"
                    c.type == ConnType.RDP && (widthText.isNotBlank() != heightText.isNotBlank()) -> "Set both width and height, or neither"
                    else -> null
                }
                if (error == null) scope.launch {
                    val final = c.copy(host = Fmt.cleanHost(c.host), port = port!!, tags = Fmt.tags(c.tags).joinToString(","),
                        extraJson = ConnExtras.encode(ex.copy(tunnels = ConnExtras.of(c).tunnels)),
                        rdpWidth = widthText.toIntOrNull() ?: 0, rdpHeight = heightText.toIntOrNull() ?: 0)
                    vm.save(final, if (credMode == "new") secret else null, if (credMode == "new") passphrase else null, credName)
                        .onSuccess { secret = ""; passphrase = ""; nav.popBackStack() }
                        .onFailure { error = if (it is VaultLockedException) "Unlock the vault to store credentials" else it.message }
                }
            }) { Text("Save connection") }
            Spacer(Modifier.padding(40.dp))
        }
    }
}
