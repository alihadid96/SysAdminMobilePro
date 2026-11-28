package com.sysadminpro.mobile.proto.net

import java.io.Closeable
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A bidirectional stream opened by the SOCKS server for a CONNECT request (e.g. an SSH direct-tcpip channel). */
interface ProxyStream : Closeable {
    val input: InputStream
    val output: OutputStream
}

/**
 * Minimal RFC 1928 SOCKS5 server (no-auth, CONNECT; IPv4, IPv6 and domain names; remote DNS).
 * Each accepted CONNECT is handed to [connector], typically an SSH "direct-tcpip" channel (dynamic forwarding).
 */
class Socks5Server(
    private val bindAddress: String,
    private val port: Int,
    private val connector: (host: String, port: Int) -> ProxyStream,
) {
    private var server: ServerSocket? = null
    @Volatile private var running = false
    val active = AtomicInteger(0)
    val total = AtomicLong(0)
    val bytes = AtomicLong(0)
    var onError: (String) -> Unit = {}
    val boundPort get() = server?.localPort ?: port

    fun start() {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(InetAddress.getByName(bindAddress), port), 50)
        server = s; running = true
        Thread({
            while (running) {
                val c = try { s.accept() } catch (_: Exception) { break }
                Thread({ handle(c) }, "socks-conn").apply { isDaemon = true; start() }
            }
        }, "socks-accept").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Exception) {}
    }

    private fun handle(client: Socket) {
        client.tcpNoDelay = true
        val inp = DataInputStream(client.getInputStream())
        val out = client.getOutputStream()
        try {
            if (inp.readUnsignedByte() != 5) { client.close(); return }
            val methods = ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }
            if (methods.none { it.toInt() == 0 }) { out.write(byteArrayOf(5, 0xFF.toByte())); out.flush(); client.close(); return }
            out.write(byteArrayOf(5, 0)); out.flush()

            if (inp.readUnsignedByte() != 5) { client.close(); return }
            val cmd = inp.readUnsignedByte(); inp.readUnsignedByte()
            val host = when (inp.readUnsignedByte()) {
                1 -> InetAddress.getByAddress(ByteArray(4).also { inp.readFully(it) }).hostAddress
                3 -> String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) }, Charsets.US_ASCII)
                4 -> InetAddress.getByAddress(ByteArray(16).also { inp.readFully(it) }).hostAddress
                else -> { reply(out, 8); client.close(); return }
            }!!
            val dport = inp.readUnsignedShort()
            if (cmd != 1) { reply(out, 7); client.close(); return } // only CONNECT
            val remote = try { connector(host, dport) } catch (e: Exception) {
                onError("SOCKS CONNECT $host:$dport failed: ${e.message}")
                reply(out, 5); client.close(); return
            }
            reply(out, 0)
            active.incrementAndGet(); total.incrementAndGet()
            val t = Thread({ pipe(remote.input, out); try { client.shutdownOutput() } catch (_: Exception) {} }, "socks-down").apply { isDaemon = true; start() }
            pipe(inp, remote.output)
            try { remote.output.close() } catch (_: Exception) {}
            t.join(60_000)
            try { remote.close() } catch (_: Exception) {}
        } catch (_: Exception) {
        } finally {
            if (active.get() > 0) active.decrementAndGet()
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun reply(out: OutputStream, code: Int) {
        out.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
    }

    private fun pipe(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(16384)
        try {
            while (true) {
                val n = src.read(buf)
                if (n < 0) break
                dst.write(buf, 0, n); dst.flush()
                bytes.addAndGet(n.toLong())
            }
        } catch (_: Exception) {}
    }
}
