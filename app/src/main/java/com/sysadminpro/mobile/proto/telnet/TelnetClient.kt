package com.sysadminpro.mobile.proto.telnet

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * RFC 854 Telnet client with option negotiation (RFC 1143 style loop avoidance):
 * BINARY, ECHO, SGA, TERMINAL-TYPE (RFC 1091) and NAWS window size (RFC 1073).
 * Note: Telnet is unencrypted.
 */
class TelnetClient(
    private val host: String,
    private val port: Int = 23,
    private val terminalType: String = "XTERM-256COLOR",
    @Volatile private var cols: Int = 80,
    @Volatile private var rows: Int = 24,
) {
    var onData: (ByteArray, Int) -> Unit = { _, _ -> }
    var onClosed: (String) -> Unit = {}

    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    @Volatile private var open = false

    private val localEnabled = BooleanArray(256)   // options we perform (WILL accepted by DO)
    private val remoteEnabled = BooleanArray(256)  // options the server performs
    @Volatile var nawsEnabled = false; private set
    val remoteEcho get() = remoteEnabled[ECHO]

    fun connect(timeoutMs: Int = 15000) {
        val s = Socket()
        s.tcpNoDelay = true
        s.keepAlive = true
        s.connect(InetSocketAddress(host, port), timeoutMs)
        socket = s; input = s.getInputStream(); output = s.getOutputStream(); open = true
        // Offer what a modern terminal client supports; servers answer DO/DONT.
        sendCommand(WILL, TTYPE); localPending[TTYPE] = true
        sendCommand(WILL, NAWS); localPending[NAWS] = true
        sendCommand(DO, SGA); remotePending[SGA] = true
    }

    private val localPending = BooleanArray(256)
    private val remotePending = BooleanArray(256)

    fun start() {
        Thread({ readLoop() }, "telnet-rx").apply { isDaemon = true; start() }
    }

    private fun readLoop() {
        val inp = input ?: return
        val buf = ByteArray(8192)
        val data = ByteArrayOutputStream()
        val sb = ByteArrayOutputStream()
        var state = S_DATA
        var cmd = 0
        var lastWasCr = false
        try {
            while (open) {
                val n = inp.read(buf)
                if (n < 0) break
                data.reset()
                for (i in 0 until n) {
                    val b = buf[i].toInt() and 0xFF
                    when (state) {
                        S_DATA -> when {
                            b == IAC -> state = S_IAC
                            lastWasCr && b == 0 && !remoteEnabled[BINARY] -> {} // CR NUL → CR
                            else -> data.write(b)
                        }
                        S_IAC -> when (b) {
                            IAC -> { data.write(IAC); state = S_DATA }
                            WILL, WONT, DO, DONT -> { cmd = b; state = S_OPT }
                            SB -> { sb.reset(); state = S_SB }
                            else -> state = S_DATA // NOP, GA, DM, etc.
                        }
                        S_OPT -> { negotiate(cmd, b); state = S_DATA }
                        S_SB -> if (b == IAC) state = S_SB_IAC else if (sb.size() < 1024) sb.write(b)
                        S_SB_IAC -> when (b) {
                            SE -> { subnegotiation(sb.toByteArray()); state = S_DATA }
                            IAC -> { sb.write(IAC); state = S_SB }
                            else -> state = S_DATA
                        }
                    }
                    lastWasCr = state == S_DATA && b == '\r'.code
                }
                if (data.size() > 0) onData(data.toByteArray(), data.size())
            }
            close("Connection closed by remote host")
        } catch (e: Exception) {
            close(if (open) (e.message ?: "Connection lost") else "Disconnected")
        }
    }

    private fun negotiate(cmd: Int, opt: Int) {
        when (cmd) {
            DO -> {
                val supported = opt == TTYPE || opt == NAWS || opt == BINARY || opt == SGA
                if (supported) {
                    if (!localEnabled[opt]) {
                        localEnabled[opt] = true
                        if (!localPending[opt]) sendCommand(WILL, opt)
                    }
                    localPending[opt] = false
                    if (opt == NAWS) { nawsEnabled = true; sendNaws() }
                } else sendCommand(WONT, opt)
            }
            DONT -> {
                if (localEnabled[opt] || localPending[opt]) {
                    localEnabled[opt] = false
                    if (!localPending[opt]) sendCommand(WONT, opt)
                    localPending[opt] = false
                    if (opt == NAWS) nawsEnabled = false
                }
            }
            WILL -> {
                val wanted = opt == ECHO || opt == SGA || opt == BINARY
                if (wanted) {
                    if (!remoteEnabled[opt]) {
                        remoteEnabled[opt] = true
                        if (!remotePending[opt]) sendCommand(DO, opt)
                    }
                    remotePending[opt] = false
                } else sendCommand(DONT, opt)
            }
            WONT -> {
                if (remoteEnabled[opt] || remotePending[opt]) {
                    remoteEnabled[opt] = false
                    if (!remotePending[opt]) sendCommand(DONT, opt)
                    remotePending[opt] = false
                }
            }
        }
    }

    private fun subnegotiation(d: ByteArray) {
        if (d.size >= 2 && (d[0].toInt() and 0xFF) == TTYPE && d[1].toInt() == 1 /* SEND */) {
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(IAC.toByte(), SB.toByte(), TTYPE.toByte(), 0 /* IS */))
            out.write(terminalType.toByteArray(Charsets.US_ASCII))
            out.write(byteArrayOf(IAC.toByte(), SE.toByte()))
            raw(out.toByteArray())
        }
    }

    private fun sendNaws() {
        if (!nawsEnabled) return
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(IAC.toByte(), SB.toByte(), NAWS.toByte()))
        for (v in intArrayOf(cols ushr 8, cols and 0xFF, rows ushr 8, rows and 0xFF)) {
            out.write(v); if (v == IAC) out.write(IAC)
        }
        out.write(byteArrayOf(IAC.toByte(), SE.toByte()))
        raw(out.toByteArray())
    }

    fun resize(c: Int, r: Int) {
        if (c == cols && r == rows) return
        cols = c; rows = r
        sendNaws()
    }

    /** Sends user data: escapes IAC and encodes CR as CR NUL (NVT) unless BINARY is negotiated. */
    fun send(data: ByteArray) {
        val out = ByteArrayOutputStream(data.size + 8)
        for (x in data) {
            val b = x.toInt() and 0xFF
            out.write(b)
            if (b == IAC) out.write(IAC)
            else if (b == '\r'.code && !localEnabled[BINARY]) out.write(0)
        }
        raw(out.toByteArray())
    }

    private fun sendCommand(cmd: Int, opt: Int) = raw(byteArrayOf(IAC.toByte(), cmd.toByte(), opt.toByte()))

    @Synchronized
    private fun raw(b: ByteArray) {
        try { output?.write(b); output?.flush() } catch (e: Exception) { close(e.message ?: "Write failed") }
    }

    fun isOpen() = open

    fun close(reason: String = "Disconnected") {
        if (!open) return
        open = false
        try { socket?.close() } catch (_: Exception) {}
        onClosed(reason)
    }

    companion object {
        const val IAC = 255; const val DONT = 254; const val DO = 253; const val WONT = 252; const val WILL = 251
        const val SB = 250; const val SE = 240
        const val BINARY = 0; const val ECHO = 1; const val SGA = 3; const val TTYPE = 24; const val NAWS = 31
        private const val S_DATA = 0; private const val S_IAC = 1; private const val S_OPT = 2; private const val S_SB = 3; private const val S_SB_IAC = 4
    }
}
