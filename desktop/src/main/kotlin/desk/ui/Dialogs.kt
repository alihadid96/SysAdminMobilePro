package desk.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.security.DeviceAuth
import com.sysadminpro.mobile.feature.ssh.HostKeyPrompter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bridges [DeviceAuth.prompt] (called from any thread) to a Compose dialog. */
object AuthBroker {
    data class Request(val title: String, val subtitle: String, val result: CompletableDeferred<Boolean>)
    val request = MutableStateFlow<Request?>(null)
    @Volatile var helloAvailable = false

    fun install() {
        DeviceAuth.prompt = { title, subtitle ->
            val r = Request(title, subtitle, CompletableDeferred())
            request.value = r
            try { r.result.await() } finally { if (request.value === r) request.value = null }
        }
    }
}

/** Asks the user for a one-time password (servers without a saved credential). */
object PasswordBroker {
    data class Request(val title: String, val message: String, val result: CompletableDeferred<String?>)
    val request = MutableStateFlow<Request?>(null)
    suspend fun ask(title: String, message: String): String? {
        val r = Request(title, message, CompletableDeferred())
        request.value = r
        return try { r.result.await() } finally { if (request.value === r) request.value = null }
    }
}

/** Yes/no confirmations. */
object ConfirmBroker {
    data class Request(val title: String, val message: String, val action: String, val result: CompletableDeferred<Boolean>)
    val request = MutableStateFlow<Request?>(null)
    suspend fun ask(title: String, message: String, action: String = "Delete"): Boolean {
        val r = Request(title, message, action, CompletableDeferred())
        request.value = r
        return try { r.result.await() } finally { if (request.value === r) request.value = null }
    }
}

@Composable
fun GlobalDialogs() {
    val auth by AuthBroker.request.collectAsState()
    auth?.let { UnlockDialog(it) }
    val hk by HostKeyPrompter.request.collectAsState()
    // The self-test answers host-key prompts itself; skip the window there.
    if (System.getProperty("sysadminpro.smoke") == null) hk?.let { r ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(if (r.previousFingerprint == null) "Unknown host key" else "HOST KEY CHANGED", color = if (r.previousFingerprint == null) MaterialTheme.colorScheme.onSurface else C.bad) },
            text = {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${r.host}:${r.port} presented a ${r.keyType} key.")
                        Text(r.fingerprint, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        if (r.previousFingerprint != null) {
                            Text("Previously trusted: ${r.previousFingerprint}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = C.warn)
                            Text("This can mean the server was reinstalled — or that someone is intercepting the connection. Only accept if you know why it changed.", color = C.bad)
                        } else Text("Verify the fingerprint with the server administrator before trusting it.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = { Button(onClick = { r.result.complete(true) }) { Text(if (r.previousFingerprint == null) "Trust and connect" else "Accept new key") } },
            dismissButton = { TextButton(onClick = { r.result.complete(false) }) { Text("Cancel") } },
        )
    }
    val pw by PasswordBroker.request.collectAsState()
    pw?.let { r ->
        var value by remember(r) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { r.result.complete(null) },
            title = { Text(r.title) },
            text = { Column { Text(r.message, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(8.dp)); Field(value, { value = it }, "Password", password = true) } },
            confirmButton = { Button(onClick = { r.result.complete(value) }, enabled = value.isNotEmpty()) { Text("Connect") } },
            dismissButton = { TextButton(onClick = { r.result.complete(null) }) { Text("Cancel") } },
        )
    }
    val cf by ConfirmBroker.request.collectAsState()
    cf?.let { r ->
        AlertDialog(
            onDismissRequest = { r.result.complete(false) },
            title = { Text(r.title) }, text = { Text(r.message) },
            confirmButton = { Button(onClick = { r.result.complete(true) }, colors = ButtonDefaults.buttonColors(containerColor = if (r.action == "Delete") C.bad else MaterialTheme.colorScheme.primary)) { Text(r.action) } },
            dismissButton = { TextButton(onClick = { r.result.complete(false) }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun UnlockDialog(r: AuthBroker.Request) {
    val scope = rememberCoroutineScope()
    val hasPw = remember(r) { DeviceAuth.hasPassword() }
    var pw by remember(r) { mutableStateOf("") }
    var pw2 by remember(r) { mutableStateOf("") }
    var error by remember(r) { mutableStateOf<String?>(null) }
    var busy by remember(r) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) r.result.complete(false) },
        title = { Text(r.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.width(420.dp)) {
                if (AuthBroker.helloAvailable) {
                    Text("Verify with Windows Hello (PIN, fingerprint or face).", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy, onClick = {
                        busy = true; error = null
                        scope.launch {
                            val ok = DeviceAuth.helloVerify(r.title)
                            busy = false
                            if (ok) r.result.complete(true) else error = "Windows Hello verification was cancelled or failed"
                        }
                    }) { Text("Use Windows Hello") }
                    HorizontalDivider()
                }
                if (hasPw) {
                    Text("Or enter your vault password.", fontWeight = FontWeight.Medium)
                    Field(pw, { pw = it }, "Vault password", password = true)
                } else {
                    Text(if (AuthBroker.helloAvailable) "Optional: set a vault password as a fallback." else
                        "Windows Hello is not set up on this PC. Create a vault password to protect saved credentials.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Field(pw, { pw = it }, "New vault password (min. 8 characters)", password = true)
                    Field(pw2, { pw2 = it }, "Repeat password", password = true)
                }
                ErrorText(error)
            }
        },
        confirmButton = {
            Button(enabled = !busy && pw.isNotEmpty(), onClick = {
                busy = true; error = null
                scope.launch {
                    val ok = withContext(Dispatchers.Default) {
                        if (hasPw) DeviceAuth.checkPassword(pw.toCharArray())
                        else if (pw.length < 8) { error = "Use at least 8 characters"; false }
                        else if (pw != pw2) { error = "Passwords do not match"; false }
                        else { DeviceAuth.setPassword(pw.toCharArray()); true }
                    }
                    busy = false
                    if (ok) r.result.complete(true) else if (hasPw) error = "Wrong password"
                }
            }) { Text(if (hasPw) "Unlock" else "Set password and unlock") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { r.result.complete(false) }) { Text("Cancel") } },
    )
}
