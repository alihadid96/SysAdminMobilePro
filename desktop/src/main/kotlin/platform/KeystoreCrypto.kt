package com.sysadminpro.mobile.core.security

import com.sun.jna.platform.win32.Crypt32Util
import com.sysadminpro.mobile.core.util.AppPaths
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class VaultLockedException : Exception("Credential vault is locked")

/**
 * Windows replacement for the Android Keystore wrapper. Two AES-256 keys (storage, vault) are generated once
 * and protected with Windows DPAPI, so they can only be unwrapped by the same Windows user account.
 */
class KeystoreCrypto(private val dir: File = AppPaths.home) {
    private val rnd = SecureRandom()
    private val storage: SecretKeySpec by lazy { loadKey("storage.key") }
    private val vault: SecretKeySpec by lazy { loadKey("vault.key") }

    private fun protect(b: ByteArray): ByteArray = if (AppPaths.isWindows) Crypt32Util.cryptProtectData(b) else b
    private fun unprotect(b: ByteArray): ByteArray = if (AppPaths.isWindows) Crypt32Util.cryptUnprotectData(b) else b

    @Synchronized
    private fun loadKey(name: String): SecretKeySpec {
        val f = File(dir, name)
        val raw = if (f.exists()) unprotect(f.readBytes()) else ByteArray(32).also { rnd.nextBytes(it); f.writeBytes(protect(it)) }
        return SecretKeySpec(raw, "AES")
    }

    private fun encryptWith(key: SecretKeySpec, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + c.doFinal(plain)
    }

    private fun decryptWith(key: SecretKeySpec, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return c.doFinal(data, 12, data.size - 12)
    }

    fun deviceSecure(): Boolean = true
    /** True on Windows: keys are bound to the user's account by DPAPI. */
    fun vaultHardwareBound(): Boolean = AppPaths.isWindows
    fun setVaultTimeout(sec: Int) {}
    fun vaultUsable(): Boolean = true

    fun encryptStorage(plain: ByteArray): ByteArray = encryptWith(storage, plain)
    fun decryptStorage(data: ByteArray): ByteArray = decryptWith(storage, data)

    fun encryptSecret(plain: String): String = Base64.getEncoder().encodeToString(encryptWith(vault, plain.toByteArray()))
    fun decryptSecret(enc: String): String = if (enc.isEmpty()) "" else String(decryptWith(vault, Base64.getDecoder().decode(enc)))
}
