package com.sysadminpro.mobile.proto.mosh

import com.sysadminpro.mobile.feature.terminal.TerminalEmulator
import com.sysadminpro.mobile.proto.Pb
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.OCBBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.TreeMap
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Result of bootstrapping mosh-server over SSH: "MOSH CONNECT <port> <key>". */
data class MoshConnectInfo(val port: Int, val key: String)

object MoshBootstrap {
    private val CONNECT = Regex("MOSH CONNECT (\\d+) ([A-Za-z0-9/+]{22})")

    /** Default server command; picks a UTF-8 locale that exists on the server. */
    const val DEFAULT_COMMAND = "MOSH_LC=\$(locale -a 2>/dev/null | grep -i -m1 -E '^(C|en_US)\\.utf-?8\$'); " +
        "mosh-server new -s -c 256 -l LANG=\${MOSH_LC:-en_US.UTF-8}"

    fun buildCommand(base: String, portRange: String): String {
        val cmd = base.ifBlank { DEFAULT_COMMAND }
        return if (portRange.isBlank() || cmd.contains(" -p ")) cmd else cmd.replace("mosh-server new", "mosh-server new -p ${portRange.trim()}")
    }

    /** Parses the server's bootstrap output; throws a descriptive error when mosh-server is missing or failed. */
    fun parse(output: String, exitCode: Int?): MoshConnectInfo {
        CONNECT.find(output)?.let { return MoshConnectInfo(it.groupValues[1].toInt(), it.groupValues[2]) }
        val o = output.lowercase()
        throw IllegalStateException(when {
            exitCode == 127 || "command not found" in o || "not found" in o && "mosh-server" in o ->
                "mosh-server is not installed on this server. Install the 'mosh' package (e.g. apt install mosh / dnf install mosh) or connect with SSH instead."
            "locale" in o || "utf-8" in o ->
                "mosh-server needs a UTF-8 locale on the server. Generate one (e.g. locale-gen en_US.UTF-8) or adjust the server command in the profile.\n${output.trim().take(400)}"
            else -> "mosh-server did not start: ${output.trim().take(400).ifBlank { "no output (exit code $exitCode)" }}"
        })
    }
}

/** AES-128-OCB3 packet sealing as used by Mosh (12-byte nonce: 4 zero bytes + 64-bit direction|sequence). */
class MoshCrypto(keyBase64: String) {
    private val key: KeyParameter

    init {
        val raw = Base64.getDecoder().decode(keyBase64.trim() + "==")
        require(raw.size == 16) { "Invalid Mosh session key" }
        key = KeyParameter(raw)
    }

    private fun cipher(encrypt: Boolean, nonce: ByteArray): OCBBlockCipher {
        @Suppress("DEPRECATION")
        val c = OCBBlockCipher(AESEngine(), AESEngine())
        c.init(encrypt, AEADParameters(key, 128, nonce))
        return c
    }

    fun seal(nonceValue: Long, plain: ByteArray): ByteArray {
        val nonce = ByteArray(12)
        for (i in 0 until 8) nonce[4 + i] = (nonceValue ushr (56 - 8 * i)).toByte()
        val c = cipher(true, nonce)
        val out = ByteArray(c.getOutputSize(plain.size))
        var n = c.processBytes(plain, 0, plain.size, out, 0)
        n += c.doFinal(out, n)
        return nonce.copyOfRange(4, 12) + out.copyOf(n)
    }

    /** Returns (nonce value, plaintext); throws on authentication failure. */
    fun open(packet: ByteArray, len: Int = packet.size): Pair<Long, ByteArray> {
        require(len >= 8 + 16) { "Packet too short" }
        val nonce = ByteArray(12)
        System.arraycopy(packet, 0, nonce, 4, 8)
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (packet[i].toLong() and 0xFF)
        val c = cipher(false, nonce)
        val out = ByteArray(c.getOutputSize(len - 8))
        var n = c.processBytes(packet, 8, len - 8, out, 0)
        n += c.doFinal(out, n)
        return v to out.copyOf(n)
    }
}

/**
 * Mosh client implementing the State Synchronization Protocol over UDP:
 * encrypted datagrams → fragments → zlib-compressed TransportBuffers.Instruction carrying
 * UserMessage (keystrokes/resizes) upstream and HostMessage (terminal diffs) downstream.
 * Survives IP changes (Wi-Fi ↔ mobile data) by re-binding the socket; the server follows the client's new address.
 */
class MoshClient(
    private val serverAddress: InetAddress,
    private val serverPort: Int,
    keyBase64: String,
    initialCols: Int,
    initialRows: Int,
) {
    var onFrame: (TerminalEmulator) -> Unit = {}
    var onBell: () -> Unit = {}
    /** Called when the remote session ends (shell exited) or the client is closed. */
    var onClosed: (String) -> Unit = {}

    private val crypto = MoshCrypto(keyBase64)
    private val lock = Object()

    @Volatile private var socket = newSocket()
    @Volatile private var running = false
    private var sendSeq = 0L
    private var nextFragmentId = 0L

    // Timestamps / RTT
    private var savedTimestamp = -1
    private var savedTimestampAt = 0L
    private var srtt = 1000.0
    private var haveRtt = false

    // Upstream (user) stream
    private val pending = ArrayList<ByteArray>()
    private var pendingSince = 0L
    private val unacked = ArrayList<Pair<Long, ByteArray>>()
    private var sentNum = 0L
    private var ackedNum = 0L
    private var lastSendAt = 0L
    private var lastNewDataSendAt = 0L
    private var shutdownRequested = false
    private var shutdownAcked = false

    // Downstream (host) stream
    private val states = TreeMap<Long, TerminalEmulator>()
    private var latestNum = 0L
    private var ackPending = false
    private var ackDeadline = 0L

    // Fragment reassembly
    private var fragId = -1L
    private val fragments = HashMap<Int, ByteArray>()
    private var fragFinal = -1

    @Volatile var lastHeardAt = 0L; private set
    private var lastHopAt = 0L
    private val startedAt = System.currentTimeMillis()
    @Volatile var closedReason: String? = null; private set

    init {
        states[0L] = TerminalEmulator(initialCols, initialRows, 0)
        resize(initialCols, initialRows)
    }

    private fun newSocket() = DatagramSocket().apply { soTimeout = 100 }

    /** True if no authentic packet arrived for a while (network down or server unreachable). */
    fun isStale(now: Long = System.currentTimeMillis()) = now - (if (lastHeardAt == 0L) startedAt else lastHeardAt) > 5000

    fun start() {
        running = true
        Thread({ receiveLoop() }, "mosh-rx").apply { isDaemon = true; start() }
        Thread({ tickLoop() }, "mosh-tx").apply { isDaemon = true; start() }
    }

    fun sendKeys(data: ByteArray) {
        if (data.isEmpty()) return
        synchronized(lock) {
            val last = pending.lastOrNull()
            val event = Pb.Writer().bytes(2, Pb.Writer().bytes(4, data).toByteArray()).toByteArray()
            if (last != null && last.isNotEmpty() && last[0] == KEYSTROKE_TAG) {
                // merge consecutive keystrokes
                val prevKeys = keysOf(last)
                pending[pending.size - 1] = Pb.Writer().bytes(2, Pb.Writer().bytes(4, prevKeys + data).toByteArray()).toByteArray()
            } else pending += event
            if (pendingSince == 0L) pendingSince = System.currentTimeMillis()
        }
    }

    fun resize(cols: Int, rows: Int) {
        synchronized(lock) {
            pending += Pb.Writer().bytes(3, Pb.Writer().int32(5, cols).int32(6, rows).toByteArray()).toByteArray()
            if (pendingSince == 0L) pendingSince = System.currentTimeMillis()
        }
    }

    /** Forces a new local UDP socket (call on network change so the server follows the new address). */
    fun hop() {
        synchronized(lock) {
            val old = socket
            socket = newSocket()
            lastHopAt = System.currentTimeMillis()
            try { old.close() } catch (_: Exception) {}
            ackPending = true; ackDeadline = 0
        }
    }

    /** Ends the remote session gracefully (SSP shutdown), then stops. */
    fun close(waitMs: Long = 1500) {
        if (!running) return
        synchronized(lock) { shutdownRequested = true; sendInstruction(System.currentTimeMillis()) }
        val end = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < end && !shutdownAcked && running) Thread.sleep(50)
        stop("Closed")
    }

    fun stop(reason: String) {
        if (!running) return
        running = false
        closedReason = reason
        try { socket.close() } catch (_: Exception) {}
        onClosed(reason)
    }

    fun latestState(): TerminalEmulator = synchronized(lock) { states[latestNum] ?: states.lastEntry().value }

    // ---------------------------------------------------------------- loops

    private fun tickLoop() {
        while (running) {
            try {
                val now = System.currentTimeMillis()
                synchronized(lock) {
                    val rto = (if (haveRtt) srtt * 1.5 + 50 else 1000.0).coerceIn(50.0, 1000.0).toLong()
                    when {
                        shutdownRequested -> if (now - lastSendAt > rto) sendInstruction(now)
                        pending.isNotEmpty() && now - pendingSince >= SEND_MINDELAY -> {
                            sentNum++
                            pending.forEach { unacked += sentNum to it }
                            pending.clear(); pendingSince = 0
                            lastNewDataSendAt = now
                            sendInstruction(now)
                        }
                        sentNum > ackedNum && now - lastSendAt > rto -> sendInstruction(now)
                        ackPending && now >= ackDeadline -> sendInstruction(now)
                        now - lastSendAt > HEARTBEAT_MS -> sendInstruction(now)
                    }
                    // Roaming: if the server has been silent, try a fresh socket (new source port / interface).
                    val silentFor = now - (if (lastHeardAt == 0L) startedAt else lastHeardAt)
                    if (silentFor > HOP_AFTER_MS && now - lastHopAt > HOP_AFTER_MS) hop()
                }
                Thread.sleep(TICK_MS)
            } catch (_: InterruptedException) { return } catch (_: Exception) { /* keep running */ }
        }
    }

    private fun receiveLoop() {
        val buf = ByteArray(65536)
        while (running) {
            val sock = socket
            try {
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                handleDatagram(pkt.data, pkt.length)
            } catch (_: SocketTimeoutException) {
            } catch (e: Exception) {
                if (!running) return
                if (sock === socket) Thread.sleep(50) // socket replaced during hop → retry with the new one
            }
        }
    }

    // ---------------------------------------------------------------- outgoing

    private fun sendInstruction(now: Long) {
        val diff = ByteArrayOutputStream()
        unacked.forEach { (num, ev) -> if (num > ackedNum) diff.write(Pb.Writer().bytes(1, ev).toByteArray()) }
        val newNum = if (shutdownRequested) -1L else sentNum
        val inst = Pb.Writer()
            .uint(1, PROTOCOL_VERSION.toLong())
            .uint(2, ackedNum)
            .uint(3, newNum)
            .uint(4, latestNum)
            .uint(5, ackedNum)
            .bytes(6, if (shutdownRequested) ByteArray(0) else diff.toByteArray())
            .toByteArray()
        val compressed = deflate(inst)
        val id = nextFragmentId++
        var offset = 0; var num = 0
        do {
            val len = minOf(FRAGMENT_PAYLOAD, compressed.size - offset)
            val last = offset + len >= compressed.size
            val frag = ByteArray(10 + len)
            for (i in 0 until 8) frag[i] = (id ushr (56 - 8 * i)).toByte()
            val combined = (if (last) 0x8000 else 0) or num
            frag[8] = (combined ushr 8).toByte(); frag[9] = combined.toByte()
            System.arraycopy(compressed, offset, frag, 10, len)
            sendPacket(frag, now)
            offset += len; num++
        } while (offset < compressed.size)
        lastSendAt = now
        ackPending = false
    }

    private fun sendPacket(payload: ByteArray, now: Long) {
        val ts = (now and 0xFFFF).toInt()
        val reply = if (savedTimestamp >= 0 && now - savedTimestampAt < 1000) {
            ((savedTimestamp + (now - savedTimestampAt)) and 0xFFFF).toInt().also { savedTimestamp = -1 }
        } else 0xFFFF
        val plain = ByteArray(4 + payload.size)
        plain[0] = (ts ushr 8).toByte(); plain[1] = ts.toByte()
        plain[2] = (reply ushr 8).toByte(); plain[3] = reply.toByte()
        System.arraycopy(payload, 0, plain, 4, payload.size)
        val sealed = crypto.seal(sendSeq++ and SEQUENCE_MASK, plain) // direction bit 0 = to server
        try { socket.send(DatagramPacket(sealed, sealed.size, serverAddress, serverPort)) } catch (_: Exception) { /* network down; retried later */ }
    }

    // ---------------------------------------------------------------- incoming

    private fun handleDatagram(data: ByteArray, len: Int) {
        val (nonce, plain) = try { crypto.open(data, len) } catch (_: Exception) { return } // not authentic
        if (nonce and DIRECTION_MASK == 0L || plain.size < 4) return
        val now = System.currentTimeMillis()
        val ts = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
        val reply = ((plain[2].toInt() and 0xFF) shl 8) or (plain[3].toInt() and 0xFF)
        synchronized(lock) {
            lastHeardAt = now
            if (ts != 0xFFFF) { savedTimestamp = ts; savedTimestampAt = now }
            if (reply != 0xFFFF) {
                val rtt = ((now and 0xFFFF).toInt() - reply) and 0xFFFF
                if (rtt in 1..4999) { srtt = if (haveRtt) srtt * 0.875 + rtt * 0.125 else rtt.toDouble(); haveRtt = true }
            }
            val frag = plain.copyOfRange(4, plain.size)
            if (frag.size < 10) return
            var id = 0L
            for (i in 0 until 8) id = (id shl 8) or (frag[i].toLong() and 0xFF)
            val combined = ((frag[8].toInt() and 0xFF) shl 8) or (frag[9].toInt() and 0xFF)
            val num = combined and 0x7FFF
            val final = combined and 0x8000 != 0
            if (id < fragId) return
            if (id != fragId) { fragId = id; fragments.clear(); fragFinal = -1 }
            fragments[num] = frag.copyOfRange(10, frag.size)
            if (final) fragFinal = num
            if (fragFinal < 0 || (0..fragFinal).any { it !in fragments }) return
            val all = ByteArrayOutputStream()
            for (i in 0..fragFinal) all.write(fragments[i]!!)
            fragments.clear(); fragFinal = -1
            val inst = try { inflate(all.toByteArray()) } catch (_: Exception) { return }
            processInstruction(inst, now)
        }
    }

    private fun processInstruction(bytes: ByteArray, now: Long) {
        var version = -1L; var oldNum = 0L; var newNum = 0L; var ackNum = 0L; var throwaway = 0L
        var diff = ByteArray(0)
        for (f in Pb.parse(bytes)) when (f.number) {
            1 -> version = f.varint
            2 -> oldNum = f.varint
            3 -> newNum = f.varint
            4 -> ackNum = f.varint
            5 -> throwaway = f.varint
            6 -> diff = f.data ?: ByteArray(0)
        }
        if (version != PROTOCOL_VERSION.toLong()) {
            stop("Mosh protocol version mismatch (server speaks $version, client speaks $PROTOCOL_VERSION). Update mosh on the server.")
            return
        }
        // Upstream acknowledgements
        if (ackNum == -1L && shutdownRequested) shutdownAcked = true
        if (ackNum != -1L && ackNum > ackedNum && ackNum <= sentNum) {
            ackedNum = ackNum
            unacked.removeAll { it.first <= ackedNum }
        }
        // Downstream state
        if (newNum == -1L) {
            ackPending = true; ackDeadline = now
            latestNum = -1L // acknowledge the server's shutdown
            sendInstruction(now)
            stop("Session ended on the server")
            return
        }
        if (newNum > latestNum && !states.containsKey(newNum)) {
            val ref = states[oldNum] ?: return // reference state discarded; wait for a retransmission based on a state we have
            val st = ref.snapshot()
            applyHostDiff(st, diff)
            states[newNum] = st
            latestNum = newNum
            states.headMap(minOf(throwaway, latestNum)).clear()
            while (states.size > MAX_STATES) states.pollFirstEntry()
            onFrame(st)
        }
        if (!ackPending) { ackPending = true; ackDeadline = now + ACK_DELAY_MS }
    }

    private fun applyHostDiff(st: TerminalEmulator, diff: ByteArray) {
        if (diff.isEmpty()) return
        for (inst in Pb.parse(diff)) {
            if (inst.number != 1 || inst.data == null) continue
            for (ext in Pb.parse(inst.data)) when (ext.number) {
                2 -> Pb.parse(ext.data!!).firstOrNull { it.number == 4 }?.data?.let { hb ->
                    if (hb.contains(7)) onBell()
                    st.append(hb)
                }
                3 -> {
                    val f = Pb.parse(ext.data!!)
                    val w = f.firstOrNull { it.number == 5 }?.varint?.toInt() ?: st.cols
                    val h = f.firstOrNull { it.number == 6 }?.varint?.toInt() ?: st.rows
                    if (w > 0 && h > 0) st.resize(w, h)
                }
            }
        }
    }

    private fun keysOf(event: ByteArray): ByteArray =
        Pb.parse(event).firstOrNull { it.number == 2 }?.data?.let { ks -> Pb.parse(ks).firstOrNull { it.number == 4 }?.data } ?: ByteArray(0)

    companion object {
        const val PROTOCOL_VERSION = 2
        private const val DIRECTION_MASK = 1L shl 63
        private const val SEQUENCE_MASK = DIRECTION_MASK - 1
        private const val FRAGMENT_PAYLOAD = 1100
        private const val TICK_MS = 10L
        private const val SEND_MINDELAY = 8L
        private const val ACK_DELAY_MS = 100L
        private const val HEARTBEAT_MS = 3000L
        private const val HOP_AFTER_MS = 10_000L
        private const val MAX_STATES = 64
        private const val KEYSTROKE_TAG: Byte = 0x12 // field 2, wire type LEN

        fun deflate(b: ByteArray): ByteArray {
            val d = Deflater()
            d.setInput(b); d.finish()
            val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
            while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
            d.end(); return out.toByteArray()
        }

        fun inflate(b: ByteArray): ByteArray {
            val i = Inflater()
            i.setInput(b)
            val out = ByteArrayOutputStream(); val buf = ByteArray(8192)
            while (!i.finished()) {
                val n = i.inflate(buf)
                if (n == 0 && (i.needsInput() || i.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > 16 * 1024 * 1024) throw IllegalStateException("Instruction too large")
            }
            i.end(); return out.toByteArray()
        }
    }
}
