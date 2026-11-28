package com.sysadminpro.mobile.core.security

import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.CredentialDao
import com.sysadminpro.mobile.core.db.CredentialEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.util.ActivityLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Secret(val username: String, val secret: String, val passphrase: String)

/**
 * Credential vault. Secrets are AES-GCM encrypted with a Keystore key and stored in the
 * SQLCipher database. The vault auto-locks after the configured idle time or when the app
 * goes to the background; unlocking requires biometric / device credential.
 */
class VaultRepository(
    private val dao: CredentialDao,
    private val crypto: KeystoreCrypto,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
) {
    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()
    private var lastUse = 0L

    val all = dao.observeAll()

    fun isUnlocked(): Boolean {
        if (!_unlocked.value) return false
        val limit = settings.value.vaultAutoLockMin * 60_000L
        if (limit > 0 && System.currentTimeMillis() - lastUse > limit) { lock(); return false }
        return true
    }

    fun lock() { _unlocked.value = false }

    /**
     * Makes sure the vault credential linked to a profile can be read, prompting for biometrics / device PIN if needed.
     * Returns false if the user cancels. Profiles without a vault credential always return true.
     */
    suspend fun ensureUnlockedFor(credentialId: Long?): Boolean {
        if (credentialId == null) return true
        val cred = get(credentialId) ?: return true
        return !cred.requireAuth || isUnlocked() || unlock()
    }

    suspend fun unlock(): Boolean {
        val ok = DeviceAuth.authenticate("Unlock credential vault", "Biometric, fingerprint or device PIN")
        if (ok) {
            _unlocked.value = true
            lastUse = System.currentTimeMillis()
            activity.log(ActivityType.VAULT, "Vault unlocked")
        } else {
            activity.log(ActivityType.VAULT, "Vault unlock failed", status = "FAILURE")
        }
        return ok
    }

    private fun touch() { lastUse = System.currentTimeMillis() }

    /** Decrypts a credential. Throws [VaultLockedException] when the vault is locked. */
    suspend fun reveal(id: Long, folderId: Long? = null): Secret {
        val c = dao.get(id) ?: throw IllegalStateException("Credential not found")
        if (folderId != null && c.allowedFolderIds.isNotBlank()) {
            val allowed = c.allowedFolderIds.split(',').mapNotNull { it.trim().toLongOrNull() }
            if (folderId !in allowed) throw SecurityException("Credential '${c.name}' is not permitted for this folder")
        }
        if (c.requireAuth && !isUnlocked()) throw VaultLockedException()
        touch()
        val s = Secret(c.username, crypto.decryptSecret(c.secretEnc), crypto.decryptSecret(c.passphraseEnc))
        dao.markUsed(id, System.currentTimeMillis())
        return s
    }

    suspend fun save(entity: CredentialEntity, secret: String?, passphrase: String?): Long {
        if (!isUnlocked()) throw VaultLockedException()
        touch()
        var e = entity
        if (secret != null) e = e.copy(secretEnc = crypto.encryptSecret(secret), lastRotatedAt = System.currentTimeMillis())
        if (passphrase != null) e = e.copy(passphraseEnc = crypto.encryptSecret(passphrase))
        return if (e.id == 0L) {
            dao.insert(e).also { activity.log(ActivityType.VAULT, "Credential '${e.name}' added") }
        } else {
            dao.update(e); activity.log(ActivityType.VAULT, "Credential '${e.name}' updated"); e.id
        }
    }

    suspend fun get(id: Long) = dao.get(id)
    suspend fun list() = dao.all()

    suspend fun delete(id: Long) {
        val c = dao.get(id) ?: return
        dao.delete(id)
        activity.log(ActivityType.VAULT, "Credential '${c.name}' deleted")
    }

    suspend fun dueForRotation(): List<CredentialEntity> {
        val now = System.currentTimeMillis()
        return dao.all().filter { it.rotateDays > 0 && now - it.lastRotatedAt > it.rotateDays * 86_400_000L }
    }

    fun hardwareBound() = crypto.vaultHardwareBound()
}
