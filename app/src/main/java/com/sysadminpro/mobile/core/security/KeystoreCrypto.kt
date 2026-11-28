package com.sysadminpro.mobile.core.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.app.KeyguardManager
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultLockedException : Exception("Credential vault is locked")

/**
 * AES-256-GCM keys held in the Android Keystore (hardware-backed where available).
 *  - "storage" key: no user auth; wraps the database passphrase and protects terminal logs.
 *  - "vault" key: requires device authentication (biometric or PIN) within [vaultTimeoutSec]
 *    when the device has a secure lock screen. Falls back to an app-locked key otherwise.
 */
class KeystoreCrypto(private val context: Context) {
    private val ks: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val prefs = context.getSharedPreferences("secure_meta", Context.MODE_PRIVATE)

    private fun key(alias: String, requireAuth: Boolean, timeoutSec: Int): SecretKey {
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (requireAuth) {
            b.setUserAuthenticationRequired(true)
            if (Build.VERSION.SDK_INT >= 30) {
                b.setUserAuthenticationParameters(timeoutSec,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            } else {
                @Suppress("DEPRECATION")
                b.setUserAuthenticationValidityDurationSeconds(timeoutSec)
            }
        }
        gen.init(b.build())
        return gen.generateKey()
    }

    private fun storageKey() = key(STORAGE_ALIAS, false, 0)

    fun deviceSecure(): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    /** True when the vault key is bound to device authentication (hardware-enforced lock). */
    fun vaultHardwareBound(): Boolean = prefs.getBoolean("vault_hw", false)

    private fun vaultKey(): SecretKey {
        (ks.getKey(VAULT_ALIAS, null) as? SecretKey)?.let { return it }
        val secure = deviceSecure()
        val timeout = prefs.getInt("vault_timeout", 300)
        val k = try { key(VAULT_ALIAS, secure, timeout) } catch (e: Exception) { key(VAULT_ALIAS, false, 0) }
        prefs.edit().putBoolean("vault_hw", secure).apply()
        return k
    }

    fun setVaultTimeout(sec: Int) { prefs.edit().putInt("vault_timeout", sec).apply() }

    private fun encryptWith(key: SecretKey, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key)
        return c.iv + c.doFinal(plain)
    }

    private fun decryptWith(key: SecretKey, data: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return c.doFinal(data, 12, data.size - 12)
    }

    fun encryptStorage(plain: ByteArray): ByteArray = encryptWith(storageKey(), plain)
    fun decryptStorage(data: ByteArray): ByteArray = decryptWith(storageKey(), data)

    /** Encrypts a vault secret. Throws [VaultLockedException] if device auth is required. */
    fun encryptSecret(plain: String): String = try {
        if (plain.isEmpty()) "" else Base64.encodeToString(encryptWith(vaultKey(), plain.toByteArray()), Base64.NO_WRAP)
    } catch (e: UserNotAuthenticatedException) { throw VaultLockedException() }

    fun decryptSecret(enc: String): String = try {
        if (enc.isEmpty()) "" else String(decryptWith(vaultKey(), Base64.decode(enc, Base64.NO_WRAP)))
    } catch (e: UserNotAuthenticatedException) { throw VaultLockedException() }

    /** Probes whether the vault key is currently usable without prompting. */
    fun vaultUsable(): Boolean = try {
        val c = Cipher.getInstance(TRANSFORM); c.init(Cipher.ENCRYPT_MODE, vaultKey()); true
    } catch (e: UserNotAuthenticatedException) { false } catch (e: Exception) { false }

    fun databasePassphrase(): ByteArray {
        val stored = prefs.getString("db_pass", null)
        if (stored != null) return decryptStorage(Base64.decode(stored, Base64.NO_WRAP))
        val pass = ByteArray(32).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString("db_pass", Base64.encodeToString(encryptStorage(pass), Base64.NO_WRAP)).commit()
        return pass
    }

    companion object {
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val STORAGE_ALIAS = "smp_storage_v1"
        private const val VAULT_ALIAS = "smp_vault_v1"
    }
}
