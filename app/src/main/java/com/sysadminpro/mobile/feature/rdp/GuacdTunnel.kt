package com.sysadminpro.mobile.feature.rdp

import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.TimeZone
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Speaks the Apache Guacamole protocol directly to a guacd gateway (which drives FreeRDP).
 * Performs the RDP handshake natively, then relays raw instructions to guacamole-common-js.
 */
class GuacdTunnel(
    private val gatewayHost: String,
    private val gatewayPort: Int,
    private val useTls: Boolean,
) {
    private var socket: Socket? = null
    private var writer: BufferedWriter? = null
    private var reader: InputStreamReader? = null
    @Volatile var closed = false; private set

    data class Params(
        val hostname: String, val port: Int, val username: String, val password: String, val domain: String,
        val security: String, val ignoreCert: Boolean, val width: Int, val height: Int, val dpi: Int, val colorDepth: Int,
    )

    fun connect(p: Params, timeoutMs: Int = 15000): String {
        val s: Socket = if (useTls) {
            val f = SSLSocketFactory.getDefault() as SSLSocketFactory
            val raw = Socket().apply { connect(InetSocketAddress(gatewayHost, gatewayPort), timeoutMs) }
            (f.createSocket(raw, gatewayHost, gatewayPort, true) as SSLSocket).apply {
                val params = sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                sslParameters = params
                startHandshake()
            }
        } else {
            Socket().apply { connect(InetSocketAddress(gatewayHost, gatewayPort), timeoutMs) }
        }
        s.soTimeout = timeoutMs
        s.tcpNoDelay = true
        socket = s
        writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
        reader = InputStreamReader(s.getInputStream(), Charsets.UTF_8)

        send(listOf("select", "rdp"))
        val args = readInstruction() ?: throw IllegalStateException("Gateway closed during handshake")
        if (args.first() == "error") throw IllegalStateException("Gateway error: ${args.getOrNull(1)}")
        require(args.first() == "args") { "Unexpected gateway reply '${args.first()}'" }
        val names = args.drop(1)

        send(listOf("size", p.width.toString(), p.height.toString(), p.dpi.toString()))
        send(listOf("audio"))
        send(listOf("video"))
        send(listOf("image", "image/png", "image/jpeg", "image/webp"))
        val versioned = names.firstOrNull()?.startsWith("VERSION_") == true
        if (versioned) send(listOf("timezone", TimeZone.getDefault().id))

        val values = mapOf(
            "hostname" to p.hostname, "port" to p.port.toString(), "username" to p.username,
            "password" to p.password, "domain" to p.domain, "security" to p.security,
            "ignore-cert" to if (p.ignoreCert) "true" else "", "width" to p.width.toString(),
            "height" to p.height.toString(), "dpi" to p.dpi.toString(), "color-depth" to p.colorDepth.toString(),
            "resize-method" to "display-update", "enable-font-smoothing" to "true",
            "server-layout" to "en-us-qwerty", "disable-audio" to "true",
        )
        val connect = mutableListOf("connect")
        names.forEachIndexed { i, n ->
            connect += if (i == 0 && versioned) n else (values[n] ?: "")
        }
        send(connect)
        val ready = readInstruction() ?: throw IllegalStateException("Gateway closed before ready")
        if (ready.first() == "error") throw IllegalStateException(ready.getOrNull(1) ?: "RDP connection refused")
        require(ready.first() == "ready") { "Unexpected '${ready.first()}' from gateway" }
        s.soTimeout = 0
        return ready.getOrNull(1) ?: ""
    }

    /** Streams raw protocol text to [sink] until the connection ends. */
    fun pump(sink: (String) -> Unit) {
        val r = reader ?: return
        val buf = CharArray(65536)
        while (!closed) {
            val n = r.read(buf)
            if (n < 0) break
            sink(String(buf, 0, n))
        }
    }

    /** Sends a pre-encoded instruction produced by the JS client. */
    fun sendRaw(instruction: String) {
        val w = writer ?: return
        synchronized(w) { w.write(instruction); w.flush() }
    }

    fun send(elements: List<String>) = sendRaw(encode(elements))

    private fun readInstruction(): List<String>? {
        val r = reader ?: return null
        val out = mutableListOf<String>()
        while (true) {
            val len = StringBuilder()
            while (true) {
                val c = r.read()
                if (c < 0) return null
                if (c == '.'.code) break
                len.append(c.toChar())
            }
            val n = len.toString().trim().toInt()
            // length counts Unicode code points
            val sb = StringBuilder()
            var count = 0
            while (count < n) {
                val c = r.read(); if (c < 0) return null
                sb.append(c.toChar())
                if (!Character.isHighSurrogate(c.toChar())) count++
            }
            out += sb.toString()
            val term = r.read()
            if (term == ';'.code) return out
            if (term != ','.code) return null
        }
    }

    fun close() {
        closed = true
        try { sendRaw(encode(listOf("disconnect"))) } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
    }

    companion object {
        fun encode(elements: List<String>): String =
            elements.joinToString(",", postfix = ";") { "${it.codePointCount(0, it.length)}.$it" }
    }
}
