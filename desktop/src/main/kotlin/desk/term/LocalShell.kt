package desk.term

import com.pty4j.PtyProcess
import com.pty4j.PtyProcessBuilder
import com.pty4j.WinSize
import com.sysadminpro.mobile.feature.terminal.TerminalClient
import com.sysadminpro.mobile.feature.terminal.TerminalEmulator
import desk.Graph
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID

/** A local shell on this PC (PowerShell, Command Prompt, WSL or Git Bash) running in a Windows pseudo console. */
class LocalShell(val kind: Kind) : TerminalClient {
    enum class Kind(val label: String) { POWERSHELL("PowerShell"), CMD("Command Prompt"), WSL("WSL"), GITBASH("Git Bash") }

    val id: String = UUID.randomUUID().toString()
    val emulator = TerminalEmulator(120, 30, Graph.settings.value.scrollback)
    val updates = MutableStateFlow(0L)
    private val dirty = java.util.concurrent.atomic.AtomicBoolean(false)
    private val ticker = Thread({
        while (alive.value) { try { Thread.sleep(16) } catch (_: InterruptedException) { break }
            if (dirty.getAndSet(false)) updates.update { it + 1 }
        }
    }, "local-tick").apply { isDaemon = true }
    val title = MutableStateFlow(kind.label)
    val alive = MutableStateFlow(true)
    private var proc: PtyProcess? = null

    fun start() {
        val cmd = command(kind) ?: throw IllegalStateException("${kind.label} is not installed on this PC")
        val env = HashMap(System.getenv()); env["TERM"] = "xterm-256color"
        val p = PtyProcessBuilder(cmd.toTypedArray()).setEnvironment(env).setDirectory(System.getProperty("user.home"))
            .setInitialColumns(emulator.cols).setInitialRows(emulator.rows).setUseWinConPty(true).start()
        proc = p
        ticker.start()
        emulator.onResponse = { write(it) }
        emulator.onTitle = { t -> if (t.isNotBlank()) title.value = t }
        Thread({
            val buf = ByteArray(16384)
            try {
                val ins = p.inputStream
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    emulator.append(buf, n)
                    dirty.set(true)
                }
            } catch (_: Exception) {}
            alive.value = false
            emulator.append("\r\n\u001b[90m[process exited — press Enter or close the tab]\u001b[0m\r\n".toByteArray())
            dirty.set(true)
        }, "local-shell-${kind.name}").apply { isDaemon = true }.start()
    }

    override fun write(data: ByteArray) {
        val p = proc ?: return
        if (!alive.value) return
        try { p.outputStream.write(data); p.outputStream.flush() } catch (_: Exception) {}
    }

    override fun resize(cols: Int, rows: Int) { try { proc?.setWinSize(WinSize(cols, rows)) } catch (_: Exception) {} }

    fun close() { try { proc?.destroy() } catch (_: Exception) {} }

    companion object {
        private fun sys32(exe: String) = File(System.getenv("WINDIR") ?: "C:\\Windows", "System32\\$exe")
        fun command(k: Kind): List<String>? = when (k) {
            Kind.POWERSHELL -> listOf("powershell.exe", "-NoLogo")
            Kind.CMD -> listOf("cmd.exe")
            Kind.WSL -> if (sys32("wsl.exe").exists()) listOf("wsl.exe") else null
            Kind.GITBASH -> listOf("C:\\Program Files\\Git\\bin\\bash.exe", "C:\\Program Files (x86)\\Git\\bin\\bash.exe")
                .firstOrNull { File(it).exists() }?.let { listOf(it, "--login", "-i") }
        }
        fun available(): List<Kind> = Kind.entries.filter { command(it) != null }
    }
}

object LocalShells {
    val list = MutableStateFlow<List<LocalShell>>(emptyList())
    fun open(kind: LocalShell.Kind): LocalShell {
        val s = LocalShell(kind)
        s.start()
        list.update { it + s }
        return s
    }
    fun get(id: String) = list.value.firstOrNull { it.id == id }
    fun close(s: LocalShell) { s.close(); list.update { it - s } }
}
