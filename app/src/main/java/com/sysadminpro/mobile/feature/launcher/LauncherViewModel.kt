package com.sysadminpro.mobile.feature.launcher

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.AuthType
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.security.VaultLockedException
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.feature.rdp.RdpManager
import com.sysadminpro.mobile.feature.rdp.RdpNeedsPasswordException
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.feature.vnc.VncManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Opens SSH/RDP sessions, handling vault unlock and one-time password prompts. */
@HiltViewModel
class LauncherViewModel @Inject constructor(
    private val ssh: SshManager,
    private val rdp: RdpManager,
    private val vnc: VncManager,
    @Suppress("unused") private val tunnels: com.sysadminpro.mobile.feature.tunnels.TunnelManager, // created early so auto-start tunnels hook into SSH
    private val vault: VaultRepository,
) : ViewModel() {
    val passwordFor = MutableStateFlow<ConnectionEntity?>(null)
    val error = MutableStateFlow<String?>(null)
    private val _navigate = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val navigate: SharedFlow<String> = _navigate

    fun launch(c: ConnectionEntity, oneTimePassword: String? = null) {
        viewModelScope.launch {
            try {
                if (c.credentialId != null) {
                    val cred = vault.get(c.credentialId)
                    if (cred == null) { error.value = "Linked vault credential no longer exists. Edit the profile."; return@launch }
                    if (cred.requireAuth && !vault.isUnlocked() && !vault.unlock()) { error.value = "Vault unlock cancelled"; return@launch }
                } else if (oneTimePassword == null && c.authType == AuthType.PASSWORD && c.type != ConnType.TELNET && c.type != ConnType.VNC) {
                    passwordFor.value = c; return@launch
                } else if (c.authType == AuthType.KEY && c.credentialId == null) {
                    error.value = "Key authentication needs a private key stored in the vault. Edit the profile and select a key."; return@launch
                }
                if (c.type in ConnType.SHELL) {
                    val s = ssh.open(c, oneTimePassword)
                    _navigate.emit("terminal?sessionId=${s.id}")
                } else if (c.type == ConnType.VNC) {
                    val s = vnc.open(c, oneTimePassword)
                    _navigate.emit("vnc/${s.id}")
                } else {
                    val s = rdp.open(c, oneTimePassword)
                    _navigate.emit("rdp/${s.id}")
                }
            } catch (e: VaultLockedException) {
                if (vault.unlock()) launch(c, oneTimePassword) else error.value = "Vault is locked"
            } catch (e: RdpNeedsPasswordException) {
                passwordFor.value = c
            } catch (e: Exception) {
                error.value = e.message ?: "Could not start session"
            }
        }
    }
}
