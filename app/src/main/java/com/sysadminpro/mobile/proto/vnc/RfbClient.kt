package com.sysadminpro.mobile.proto.vnc

import org.bouncycastle.crypto.engines.DESEngine
import org.bouncycastle.crypto.params.KeyParameter
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.zip.Inflater

class RfbAuthException(msg: String) : Exception(msg)

/**
 * RFB 3.3/3.7/3.8 (VNC) client. Security: None, VNC Authentication (DES challenge).
 * Encodings: ZRLE, Hextile, RRE, CopyRect, Raw, DesktopSize and LastRect pseudo-encodings.
 * The framebuffer is kept as 0xAARRGGBB ints; all reads happen on the caller's reader thread.
 */
class RfbClient(private val host: String, private val port: Int = 5900) {
    var onResize: (Int, Int) -> Unit = { _, _ -> }
    var onUpdate: (x: Int, y: Int, w: Int, h: Int) -> Unit = { _, _, _, _ -> }
    var onFrameComplete: () -> Unit = {}
    var onClipboard: (String) -> Unit = {}
    var onBell: () -> Unit = {}
    var onClosed: (String) -> Unit = {}
    /** Server refused a SetDesktopSize request (status code per RFB ExtendedDesktopSize). */
    var onResizeRejected: (Int) -> Unit = {}
    /** True once the server announced ExtendedDesktopSize support (remote resolution can be changed). */
    @Volatile var supportsResize = false; private set
    /** Status of the last ExtendedDesktopSize notification (0 = OK, 1 prohibited, 2 out of resources, 3 invalid layout). */
    @Volatile var lastResizeStatus = -1; private set
    private var screenId = 0
    /** ExtendedDesktopSize notifications received (diagnostics). */
    val resizeLog = java.util.concurrent.CopyOnWriteArrayList<String>()

    var width = 0; private set
    var height = 0; private set
    var desktopName = ""; private set
    var protocolVersion = ""; private set
    @Volatile var pixels = IntArray(0); private set
    @Volatile var bytesReceived = 0L; private set
    @Volatile var lastUpdateMs = 0L; private set
    @Volatile var lastFrameLatencyMs = 0L; private set

    private lateinit var socket: Socket
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    private val zrleInflater = Inflater()
    @Volatile private var open = false
    private var requestedAt = 0L

    /** Connects, authenticates and initialises the session. Throws [RfbAuthException] on bad passwords. */
    fun connect(password: String?, timeoutMs: Int = 15000, shared: Boolean = true) {
        val target = InetSocketAddress(host, port) // resolve outside apply{}: inside it `port` would mean Socket.port (0)
        socket = Socket().also { it.tcpNoDelay = true; it.keepAlive = true; it.connect(target, timeoutMs); it.soTimeout = timeoutMs }
        input = DataInputStream(CountingStream(BufferedInputStream(socket.getInputStream(), 65536)))
        output = DataOutputStream(socket.getOutputStream())
        open = true
        try {
            handshake(password)
            output.writeByte(if (shared) 1 else 0); output.flush()
            width = input.readUnsignedShort(); height = input.readUnsignedShort()
            input.skipFully(16) // server pixel format (we set our own)
            val nameLen = input.readInt()
            desktopName = String(input.readN(nameLen.coerceIn(0, 4096)), Charsets.UTF_8)
            pixels = IntArray(width * height)
            setPixelFormat(); setEncodings()
            socket.soTimeout = 0
            onResize(width, height)
        } catch (e: Exception) {
            open = false
            try { socket.close() } catch (_: Exception) {}
            throw e
        }
    }

    private fun handshake(password: String?) {
        val ver = String(input.readN(12), Charsets.US_ASCII)
        if (!ver.startsWith("RFB ")) throw IllegalStateException("Not a VNC server (got '${ver.trim()}')")
        val major = ver.substring(4, 7).toIntOrNull() ?: 3
        val minor = ver.substring(8, 11).toIntOrNull() ?: 3
        val useMinor = if (major > 3) 8 else when { minor >= 8 -> 8; minor == 7 -> 7; else -> 3 }
        protocolVersion = "3.$useMinor"
        output.write("RFB 003.00$useMinor\n".toByteArray(Charsets.US_ASCII)); output.flush()

        val secType: Int
        if (useMinor == 3) {
            secType = input.readInt()
            if (secType == 0) throw IllegalStateException("Server refused connection: ${readReason()}")
        } else {
            val n = input.readUnsignedByte()
            if (n == 0) throw IllegalStateException("Server refused connection: ${readReason()}")
            val types = (0 until n).map { input.readUnsignedByte() }
            secType = when {
                SEC_VNC in types && !password.isNullOrEmpty() -> SEC_VNC
                SEC_NONE in types -> SEC_NONE
                SEC_VNC in types -> throw RfbAuthException("This VNC server requires a password")
                else -> throw IllegalStateException("Unsupported VNC security types $types (supported: None, VNC password). " +
                    "Disable encryption-only modes such as VeNCrypt/RA2 on the server or tunnel VNC through SSH.")
            }
            output.writeByte(secType); output.flush()
        }
        when (secType) {
            SEC_NONE -> if (useMinor == 8) checkSecurityResult()
            SEC_VNC -> {
                if (password.isNullOrEmpty()) throw RfbAuthException("This VNC server requires a password")
                val challenge = input.readN(16)
                output.write(desResponse(password, challenge)); output.flush()
                checkSecurityResult()
            }
            else -> throw IllegalStateException("Unsupported VNC security type $secType")
        }
    }

    private fun checkSecurityResult() {
        val r = input.readInt()
        if (r != 0) {
            val reason = if (protocolVersion == "3.8") readReason() else ""
            throw RfbAuthException("VNC authentication failed${if (reason.isNotBlank()) ": $reason" else ""}")
        }
    }

    private fun readReason(): String = try { String(input.readN(input.readInt().coerceIn(0, 4096)), Charsets.UTF_8) } catch (_: Exception) { "" }

    private fun setPixelFormat() {
        synchronized(output) {
            output.writeByte(0); output.write(ByteArray(3))
            output.writeByte(32); output.writeByte(24); output.writeByte(0); output.writeByte(1) // bpp, depth, little-endian, true colour
            output.writeShort(255); output.writeShort(255); output.writeShort(255)
            output.writeByte(16); output.writeByte(8); output.writeByte(0); output.write(ByteArray(3))
            output.flush()
        }
    }

    private fun setEncodings() {
        val enc = intArrayOf(ENC_ZRLE, ENC_HEXTILE, ENC_COPYRECT, ENC_RRE, ENC_RAW, ENC_EXT_DESKTOP_SIZE, ENC_DESKTOP_SIZE, ENC_LAST_RECT)
        synchronized(output) {
            output.writeByte(2); output.writeByte(0); output.writeShort(enc.size)
            enc.forEach { output.writeInt(it) }
            output.flush()
        }
    }

    fun requestUpdate(incremental: Boolean, x: Int = 0, y: Int = 0, w: Int = width, h: Int = height) {
        if (!open) return
        requestedAt = System.currentTimeMillis()
        send {
            it.writeByte(3); it.writeByte(if (incremental) 1 else 0)
            it.writeShort(x); it.writeShort(y); it.writeShort(w); it.writeShort(h)
        }
    }

    /** Asks the server to change the remote desktop resolution (ExtendedDesktopSize / SetDesktopSize). */
    fun setDesktopSize(w: Int, h: Int) = send {
        it.writeByte(251); it.writeByte(0); it.writeShort(w); it.writeShort(h)
        it.writeByte(1); it.writeByte(0)
        it.writeInt(screenId); it.writeShort(0); it.writeShort(0); it.writeShort(w); it.writeShort(h); it.writeInt(0)
    }

    fun pointer(buttonMask: Int, x: Int, y: Int) = send {
        it.writeByte(5); it.writeByte(buttonMask); it.writeShort(x.coerceIn(0, maxOf(0, width - 1))); it.writeShort(y.coerceIn(0, maxOf(0, height - 1)))
    }

    fun key(down: Boolean, keysym: Int) = send {
        it.writeByte(4); it.writeByte(if (down) 1 else 0); it.writeShort(0); it.writeInt(keysym)
    }

    fun clipboard(text: String) = send {
        val b = text.toByteArray(Charsets.ISO_8859_1)
        it.writeByte(6); it.write(ByteArray(3)); it.writeInt(b.size); it.write(b)
    }

    /** Single writer thread: input events come from the UI thread, where Android forbids network I/O. */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vnc-tx").apply { isDaemon = true } }

    // Not inline: ART's verifier rejects inlined lambdas inside synchronized+try blocks.
    private fun send(block: (DataOutputStream) -> Unit) {
        if (!open) return
        try {
            writer.execute {
                if (!open) return@execute
                val ok = try {
                    synchronized(output) { block(output); output.flush() }
                    true
                } catch (e: Exception) { false }
                if (!ok) close("Connection lost")
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    /** Message loop; blocks until the connection ends. Requests a full frame first. */
    fun run() {
        requestUpdate(false)
        try {
            while (open) {
                when (val type = input.readUnsignedByte()) {
                    0 -> { readFramebufferUpdate(); requestUpdate(true) }
                    1 -> { input.readByte(); input.readUnsignedShort(); val n = input.readUnsignedShort(); input.skipFully(n * 6) }
                    2 -> onBell()
                    3 -> { input.skipFully(3); val len = input.readInt(); val b = input.readN(len.coerceIn(0, 1 shl 20)); onClipboard(String(b, Charsets.ISO_8859_1)) }
                    else -> throw IllegalStateException("Unknown server message $type")
                }
            }
        } catch (e: Exception) {
            close(if (e is EOFException) "Server closed the connection" else e.message ?: "Connection lost")
        }
    }

    private fun readFramebufferUpdate() {
        input.readByte()
        val n = input.readUnsignedShort()
        for (i in 0 until n) {
            val x = input.readUnsignedShort(); val y = input.readUnsignedShort()
            val w = input.readUnsignedShort(); val h = input.readUnsignedShort()
            when (val enc = input.readInt()) {
                ENC_RAW -> readRaw(x, y, w, h)
                ENC_COPYRECT -> copyRect(x, y, w, h, input.readUnsignedShort(), input.readUnsignedShort())
                ENC_RRE -> readRre(x, y, w, h)
                ENC_HEXTILE -> readHextile(x, y, w, h)
                ENC_ZRLE -> readZrle(x, y, w, h)
                ENC_DESKTOP_SIZE -> { resizeFramebuffer(w, h); continue }
                ENC_EXT_DESKTOP_SIZE -> {
                    val screens = input.readUnsignedByte(); input.skipFully(3)
                    for (i in 0 until screens) {
                        val id = input.readInt(); input.skipFully(12)
                        if (i == 0) screenId = id
                    }
                    supportsResize = true
                    lastResizeStatus = y
                    resizeLog += "reason=$x status=$y ${w}x$h"
                    if (y == 0 && (w != width || h != height) && w > 0 && h > 0) resizeFramebuffer(w, h)
                    else if (y != 0) onResizeRejected(y)
                    continue
                }
                ENC_LAST_RECT -> break
                else -> throw IllegalStateException("Server sent unsupported encoding $enc")
            }
            onUpdate(x, y, w, h)
        }
        lastUpdateMs = System.currentTimeMillis()
        if (requestedAt > 0) lastFrameLatencyMs = lastUpdateMs - requestedAt
        onFrameComplete()
    }

    private fun resizeFramebuffer(w: Int, h: Int) {
        width = w; height = h
        pixels = IntArray(w * h)
        onResize(w, h)
        requestUpdate(false)
    }

    // ---------------------------------------------------------------- decoders

    private fun pix(b: ByteArray, o: Int) = (0xFF shl 24) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 1].toInt() and 0xFF) shl 8) or (b[o].toInt() and 0xFF)
    private fun readPixel(s: DataInputStream): Int { val b = s.readN(4); return pix(b, 0) }

    private fun fill(x: Int, y: Int, w: Int, h: Int, c: Int) {
        val p = pixels; val W = width
        for (yy in y until minOf(y + h, height)) { val base = yy * W; for (xx in x until minOf(x + w, W)) p[base + xx] = c }
    }

    private fun readRaw(x: Int, y: Int, w: Int, h: Int) {
        val row = ByteArray(w * 4)
        for (yy in 0 until h) {
            input.readFully(row)
            if (y + yy >= height) continue
            val base = (y + yy) * width + x
            for (xx in 0 until w) if (x + xx < width) pixels[base + xx] = pix(row, xx * 4)
        }
    }

    private fun copyRect(x: Int, y: Int, w: Int, h: Int, sx: Int, sy: Int) {
        val p = pixels
        val tmp = IntArray(w * h)
        for (yy in 0 until h) System.arraycopy(p, (sy + yy) * width + sx, tmp, yy * w, w)
        for (yy in 0 until h) System.arraycopy(tmp, yy * w, p, (y + yy) * width + x, w)
    }

    private fun readRre(x: Int, y: Int, w: Int, h: Int) {
        val n = input.readInt()
        fill(x, y, w, h, readPixel(input))
        for (i in 0 until n) {
            val c = readPixel(input)
            val sx = input.readUnsignedShort(); val sy = input.readUnsignedShort()
            val sw = input.readUnsignedShort(); val sh = input.readUnsignedShort()
            fill(x + sx, y + sy, sw, sh, c)
        }
    }

    private fun readHextile(x: Int, y: Int, w: Int, h: Int) {
        var bg = 0xFF000000.toInt(); var fg = 0xFFFFFFFF.toInt()
        var ty = y
        while (ty < y + h) {
            val th = minOf(16, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tw = minOf(16, x + w - tx)
                val sub = input.readUnsignedByte()
                if (sub and 1 != 0) readRaw(tx, ty, tw, th)
                else {
                    if (sub and 2 != 0) bg = readPixel(input)
                    fill(tx, ty, tw, th, bg)
                    if (sub and 4 != 0) fg = readPixel(input)
                    if (sub and 8 != 0) {
                        val count = input.readUnsignedByte()
                        for (i in 0 until count) {
                            val c = if (sub and 16 != 0) readPixel(input) else fg
                            val xy = input.readUnsignedByte(); val wh = input.readUnsignedByte()
                            fill(tx + (xy shr 4), ty + (xy and 15), (wh shr 4) + 1, (wh and 15) + 1, c)
                        }
                    }
                }
                tx += 16
            }
            ty += 16
        }
    }

    private fun readZrle(x: Int, y: Int, w: Int, h: Int) {
        val len = input.readInt()
        val compressed = input.readN(len)
        zrleInflater.setInput(compressed)
        val s = DataInputStream(InflaterSource(zrleInflater))
        var ty = y
        while (ty < y + h) {
            val th = minOf(64, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tw = minOf(64, x + w - tx)
                zrleTile(s, tx, ty, tw, th)
                tx += 64
            }
            ty += 64
        }
    }

    private fun cpixel(s: DataInputStream): Int {
        val b0 = s.readUnsignedByte(); val b1 = s.readUnsignedByte(); val b2 = s.readUnsignedByte()
        return (0xFF shl 24) or (b2 shl 16) or (b1 shl 8) or b0
    }

    private fun runLength(s: DataInputStream): Int {
        var len = 1
        while (true) { val b = s.readUnsignedByte(); len += b; if (b != 255) return len }
    }

    private fun zrleTile(s: DataInputStream, tx: Int, ty: Int, tw: Int, th: Int) {
        val sub = s.readUnsignedByte()
        val p = pixels; val W = width
        fun put(i: Int, c: Int) { val px = tx + i % tw; val py = ty + i / tw; if (px < W && py < height) p[py * W + px] = c }
        when {
            sub == 0 -> for (i in 0 until tw * th) put(i, cpixel(s))
            sub == 1 -> fill(tx, ty, tw, th, cpixel(s))
            sub in 2..16 -> {
                val palette = IntArray(sub) { cpixel(s) }
                val bits = when { sub == 2 -> 1; sub <= 4 -> 2; else -> 4 }
                val mask = (1 shl bits) - 1
                for (row in 0 until th) {
                    var byte = 0; var nbits = 0
                    for (col in 0 until tw) {
                        if (nbits == 0) { byte = s.readUnsignedByte(); nbits = 8 }
                        nbits -= bits
                        put(row * tw + col, palette[(byte shr nbits) and mask])
                    }
                }
            }
            sub == 128 -> {
                var i = 0
                while (i < tw * th) { val c = cpixel(s); val n = runLength(s); repeat(n) { if (i < tw * th) put(i++, c) } }
            }
            sub >= 130 -> {
                val palette = IntArray(sub - 128) { cpixel(s) }
                var i = 0
                while (i < tw * th) {
                    val b = s.readUnsignedByte()
                    val c = palette[(b and 0x7F).coerceAtMost(palette.size - 1)]
                    val n = if (b and 0x80 != 0) runLength(s) else 1
                    repeat(n) { if (i < tw * th) put(i++, c) }
                }
            }
            else -> throw IllegalStateException("Invalid ZRLE subencoding $sub")
        }
    }

    fun isOpen() = open

    fun close(reason: String = "Disconnected") {
        if (!open) return
        open = false
        writer.shutdown()
        try { socket.close() } catch (_: Exception) {}
        onClosed(reason)
    }

    // ---------------------------------------------------------------- helpers

    private fun DataInputStream.readN(n: Int): ByteArray { val b = ByteArray(n); readFully(b); return b }
    private fun DataInputStream.skipFully(n: Int) { var left = n; while (left > 0) { val s = skipBytes(left); if (s <= 0) { readByte(); left-- } else left -= s } }

    private inner class CountingStream(private val src: InputStream) : InputStream() {
        override fun read(): Int { val r = src.read(); if (r >= 0) bytesReceived++; return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val n = src.read(b, off, len); if (n > 0) bytesReceived += n; return n }
        override fun available() = src.available()
        override fun close() = src.close()
    }

    /** Streams decompressed bytes from the persistent ZRLE inflater (input must already be set). */
    private class InflaterSource(private val inf: Inflater) : InputStream() {
        private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (true) {
                val n = inf.inflate(b, off, len)
                if (n > 0) return n
                if (inf.needsInput() || inf.finished() || inf.needsDictionary()) throw EOFException("ZRLE data truncated")
            }
        }
    }

    companion object {
        const val SEC_NONE = 1; const val SEC_VNC = 2
        const val ENC_RAW = 0; const val ENC_COPYRECT = 1; const val ENC_RRE = 2; const val ENC_HEXTILE = 5; const val ENC_ZRLE = 16
        const val ENC_DESKTOP_SIZE = -223; const val ENC_LAST_RECT = -224; const val ENC_EXT_DESKTOP_SIZE = -308

        /** VNC authentication: DES-encrypt the challenge with the password (max 8 chars, bit-reversed bytes). */
        fun desResponse(password: String, challenge: ByteArray): ByteArray {
            val key = ByteArray(8)
            val pw = password.toByteArray(Charsets.ISO_8859_1)
            for (i in 0 until minOf(8, pw.size)) key[i] = reverseBits(pw[i])
            val des = DESEngine()
            des.init(true, KeyParameter(key))
            val out = ByteArray(16)
            des.processBlock(challenge, 0, out, 0)
            des.processBlock(challenge, 8, out, 8)
            return out
        }

        private fun reverseBits(b: Byte): Byte {
            var v = b.toInt() and 0xFF; var r = 0
            repeat(8) { r = (r shl 1) or (v and 1); v = v shr 1 }
            return r.toByte()
        }

        /** X11 keysym for a Unicode character (Latin-1 maps directly, others use the 0x01000000 Unicode range). */
        fun keysymForChar(c: Int): Int = when {
            c == '\n'.code || c == '\r'.code -> 0xFF0D
            c == '\t'.code -> 0xFF09
            c == 8 || c == 0x7F -> 0xFF08
            c == 0x1B -> 0xFF1B
            c in 0x20..0x7E || c in 0xA0..0xFF -> c
            else -> 0x01000000 or c
        }

    }
}
