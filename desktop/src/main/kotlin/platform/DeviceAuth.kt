package com.sysadminpro.mobile.core.security

import com.sysadminpro.mobile.core.util.AppPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Vault unlock on Windows: Windows Hello (PIN, fingerprint, face) when it is set up, otherwise a vault password.
 * The UI installs [prompt]; it decides which method to offer.
 */
object DeviceAuth {
    /** Installed by the UI: shows the unlock dialog and returns true when the user is verified. */
    @Volatile var prompt: suspend (title: String, subtitle: String) -> Boolean = { _, _ -> false }

    suspend fun authenticate(title: String, subtitle: String = "Confirm your identity"): Boolean = prompt(title, subtitle)

    // ---------------- Windows Hello (UserConsentVerifier via Windows PowerShell 5.1 / WinRT)

    private const val PS_PRELUDE = """
${'$'}ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
${'$'}asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | ? { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
function Await(${'$'}op, [Type]${'$'}t) { ${'$'}task = ${'$'}asTask.MakeGenericMethod(${'$'}t).Invoke(${'$'}null, @(${'$'}op)); ${'$'}task.Wait(-1) | Out-Null; ${'$'}task.Result }
[Windows.Security.Credentials.UI.UserConsentVerifier,Windows.Security.Credentials.UI,ContentType=WindowsRuntime] | Out-Null
"""

    private fun powershell(script: String, timeoutSec: Long): String? = try {
        val p = ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", "-")
            .redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(script) }
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)) out.trim() else { p.destroy(); null }
    } catch (_: Exception) { null }

    /** "Available" when Windows Hello can be used on this PC. */
    suspend fun helloAvailable(): Boolean = withContext(Dispatchers.IO) {
        if (!AppPaths.isWindows) return@withContext false
        powershell(PS_PRELUDE + "Await ([Windows.Security.Credentials.UI.UserConsentVerifier]::CheckAvailabilityAsync()) ([Windows.Security.Credentials.UI.UserConsentVerifierAvailability])", 20)
            ?.lineSequence()?.lastOrNull()?.trim() == "Available"
    }

    suspend fun helloVerify(message: String): Boolean = withContext(Dispatchers.IO) {
        val msg = message.replace("'", "''")
        powershell(PS_PRELUDE + "Await ([Windows.Security.Credentials.UI.UserConsentVerifier]::RequestVerificationAsync('$msg')) ([Windows.Security.Credentials.UI.UserConsentVerificationResult])", 120)
            ?.lineSequence()?.lastOrNull()?.trim() == "Verified"
    }

    // ---------------- Vault password (PBKDF2-SHA256, 210k iterations)

    private val pwFile get() = File(AppPaths.home, "vault.pw")
    fun hasPassword() = pwFile.exists()

    private fun hash(pw: CharArray, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pw, salt, 210_000, 256)).encoded

    fun setPassword(pw: CharArray) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        pwFile.writeBytes(salt + hash(pw, salt))
    }

    fun checkPassword(pw: CharArray): Boolean {
        val b = pwFile.takeIf { it.exists() }?.readBytes() ?: return false
        return MessageDigest.isEqual(b.copyOfRange(16, b.size), hash(pw, b.copyOfRange(0, 16)))
    }
}
