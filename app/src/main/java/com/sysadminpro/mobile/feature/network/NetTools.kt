package com.sysadminpro.mobile.feature.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.sqrt

object Limits {
    const val MAX_PING_COUNT = 1000
    const val MIN_PING_INTERVAL = 0.2
    const val MAX_HOPS = 30
    const val MAX_MTR_ROUNDS = 3600
}

@Serializable
data class PingReply(val seq: Int, val timeMs: Double?, val ttl: Int?, val raw: String)

@Serializable
data class PingStats(
    val sent: Int = 0, val received: Int = 0, val lossPct: Double = 0.0,
    val minMs: Double? = null, val maxMs: Double? = null, val avgMs: Double? = null, val stdDevMs: Double? = null,
) {
    companion object {
        fun from(replies: List<PingReply>, sent: Int): PingStats {
            val times = replies.mapNotNull { it.timeMs }
            val avg = times.takeIf { it.isNotEmpty() }?.average()
            val sd = avg?.let { a -> sqrt(times.sumOf { (it - a) * (it - a) } / times.size) }
            val s = maxOf(sent, replies.size)
            return PingStats(s, times.size, if (s == 0) 0.0 else (s - times.size) * 100.0 / s,
                times.minOrNull(), times.maxOrNull(), avg, sd)
        }
    }
}

sealed class PingEvent {
    data class Line(val text: String) : PingEvent()
    data class Reply(val reply: PingReply) : PingEvent()
    data class Done(val exitCode: Int) : PingEvent()
}

@Serializable
data class Hop(
    val ttl: Int, val ip: String? = null, val hostname: String? = null, val rttMs: List<Double> = emptyList(),
    val timedOut: Boolean = false, val reached: Boolean = false,
) {
    val avg: Double? get() = rttMs.takeIf { it.isNotEmpty() }?.average()
}

@Serializable
data class MtrHop(
    val ttl: Int, val ip: String?, val hostname: String? = null, val sent: Int = 0, val received: Int = 0,
    val last: Double? = null, val best: Double? = null, val worst: Double? = null, val sum: Double = 0.0,
) {
    val loss: Double get() = if (sent == 0) 0.0 else (sent - received) * 100.0 / sent
    val avg: Double? get() = if (received == 0) null else sum / received
}

@Serializable
data class PortResult(val host: String, val port: Int, val open: Boolean, val timeMs: Long, val error: String? = null, val banner: String = "")

@Serializable
data class HttpResult(
    val url: String, val status: Int, val message: String, val timeMs: Long, val headers: Map<String, String>,
    val tlsProtocol: String? = null, val cipher: String? = null, val error: String? = null, val redirect: String? = null,
)

@Serializable
data class CertInfo(
    val subject: String, val issuer: String, val notBefore: Long, val notAfter: Long, val serial: String,
    val sigAlg: String, val keyAlg: String, val keySize: Int, val sans: List<String>, val sha256: String,
)

@Serializable
data class SslResult(
    val host: String, val port: Int, val trusted: Boolean, val trustError: String? = null, val hostnameMatch: Boolean,
    val protocol: String? = null, val cipher: String? = null, val chain: List<CertInfo> = emptyList(),
    val protocolSupport: Map<String, String> = emptyMap(), val error: String? = null,
) {
    val daysLeft: Long? get() = chain.firstOrNull()?.let { (it.notAfter - System.currentTimeMillis()) / 86_400_000L }
}

@Serializable
data class LocalNetInfo(
    val transport: String, val interfaceName: String?, val addresses: List<String>, val gateway: List<String>,
    val dns: List<String>, val interfaces: List<String>,
)

object NetTools {
    private val pingBin: String get() = if (File("/system/bin/ping").exists()) "/system/bin/ping" else "ping"
    private val ping6Bin: String get() = if (File("/system/bin/ping6").exists()) "/system/bin/ping6" else "ping6"

    private val reFrom = Regex("""[Ff]rom\s+(?:\S+\s+\()?([0-9a-fA-F.:]+?)\)?:?\s+icmp_seq""")
    private val reTime = Regex("""time[=<]\s*([0-9.]+)\s*ms""")
    private val reTtl = Regex("""ttl=(\d+)""")
    private val reSeq = Regex("""icmp_seq=(\d+)""")

    fun isIpv6Literal(s: String) = s.contains(':')

    suspend fun resolvesToIpv6(host: String): Boolean = withContext(Dispatchers.IO) {
        if (isIpv6Literal(host)) true else try { InetAddress.getByName(host) is Inet6Address } catch (_: Exception) { false }
    }

    private fun pingCmd(target: String, v6: Boolean, vararg args: String): List<String> =
        listOf(if (v6) ping6Bin else pingBin, "-n") + args.toList() + target

    /** Live ping. Emits each output line and parsed replies; cancel the collector to stop. */
    fun ping(target: String, count: Int, interval: Double, timeoutSec: Int, v6: Boolean): Flow<PingEvent> = channelFlow {
        val c = count.coerceIn(1, Limits.MAX_PING_COUNT)
        val i = interval.coerceAtLeast(Limits.MIN_PING_INTERVAL)
        val p = ProcessBuilder(pingCmd(target, v6, "-c", c.toString(), "-i", String.format(java.util.Locale.US, "%.1f", i),
            "-W", timeoutSec.coerceIn(1, 30).toString())).redirectErrorStream(true).start()
        launch(Dispatchers.IO) {
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    trySend(PingEvent.Line(line))
                    val seq = reSeq.find(line)?.groupValues?.get(1)?.toIntOrNull()
                    val time = reTime.find(line)?.groupValues?.get(1)?.toDoubleOrNull()
                    if (seq != null && time != null) {
                        trySend(PingEvent.Reply(PingReply(seq, time, reTtl.find(line)?.groupValues?.get(1)?.toIntOrNull(), line)))
                    }
                }
            } catch (_: Exception) {}
            val code = try { p.waitFor() } catch (_: Exception) { -1 }
            trySend(PingEvent.Done(code))
            close()
        }
        awaitClose { p.destroy() }
    }.flowOn(Dispatchers.IO)

    /** Single probe with a given TTL; returns (responder ip, reached, rtt). */
    private fun probe(target: String, ttl: Int?, v6: Boolean, timeoutSec: Int = 2): Triple<String?, Boolean, Double?> {
        val args = mutableListOf("-c", "1", "-W", timeoutSec.toString())
        if (ttl != null) { args += "-t"; args += ttl.toString() }
        return try {
            val p = ProcessBuilder(pingCmd(target, v6, *args.toTypedArray())).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            val time = reTime.find(out)?.groupValues?.get(1)?.toDoubleOrNull()
            val from = reFrom.find(out)?.groupValues?.get(1)
            val exceeded = out.contains("exceeded", true) || out.contains("Time to live", true)
            when {
                time != null && !exceeded -> Triple(from ?: target, true, time)
                from != null -> Triple(from, false, null)
                else -> Triple(null, false, null)
            }
        } catch (e: Exception) { Triple(null, false, null) }
    }

    suspend fun reverse(ip: String): String? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(2500) {
            try { InetAddress.getByName(ip).canonicalHostName.takeIf { it != ip } } catch (_: Exception) { null }
        }
    }

    /** ICMP traceroute built on TTL-limited pings (no root required). */
    fun traceroute(target: String, maxHops: Int, v6: Boolean, resolveNames: Boolean): Flow<Hop> = channelFlow {
        val hops = maxHops.coerceIn(1, Limits.MAX_HOPS)
        for (ttl in 1..hops) {
            if (!isActive) break
            val (ip, reached, _) = probe(target, ttl, v6)
            if (ip == null) { send(Hop(ttl, timedOut = true)); continue }
            val rtts = mutableListOf<Double>()
            repeat(3) { probe(ip, null, v6, 1).third?.let { rtts += it } }
            val name = if (resolveNames) reverse(ip) else null
            send(Hop(ttl, ip, name, rtts, timedOut = false, reached = reached))
            if (reached) break
        }
    }.flowOn(Dispatchers.IO)

    /** Continuous MTR-style monitoring. Emits the full hop table after each round. */
    fun mtr(target: String, maxHops: Int, v6: Boolean, intervalMs: Long, rounds: Int): Flow<List<MtrHop>> = channelFlow {
        val discovered = mutableListOf<MtrHop>()
        for (ttl in 1..maxHops.coerceIn(1, Limits.MAX_HOPS)) {
            if (!isActive) break
            val (ip, reached, _) = probe(target, ttl, v6, 1)
            discovered += MtrHop(ttl, ip, if (ip != null) reverse(ip) else null)
            send(discovered.toList())
            if (reached) break
        }
        var table = discovered.toList()
        var r = 0
        while (isActive && r < rounds.coerceIn(1, Limits.MAX_MTR_ROUNDS)) {
            r++
            table = coroutineScope {
                table.map { h ->
                    async(Dispatchers.IO) {
                        if (h.ip == null) h.copy(sent = h.sent + 1)
                        else {
                            val rtt = probe(h.ip, null, v6, 1).third
                            if (rtt == null) h.copy(sent = h.sent + 1)
                            else h.copy(sent = h.sent + 1, received = h.received + 1, last = rtt,
                                best = minOf(h.best ?: rtt, rtt), worst = maxOf(h.worst ?: rtt, rtt), sum = h.sum + rtt)
                        }
                    }
                }.awaitAll()
            }
            send(table)
            delay(intervalMs.coerceAtLeast(500))
        }
    }.flowOn(Dispatchers.IO)

    suspend fun tcpConnect(host: String, port: Int, timeoutMs: Int = 3000, grabBanner: Boolean = false): PortResult =
        withContext(Dispatchers.IO) {
            val start = System.nanoTime()
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, port), timeoutMs)
                    val ms = (System.nanoTime() - start) / 1_000_000
                    var banner = ""
                    if (grabBanner) {
                        s.soTimeout = 1200
                        try {
                            if (port in listOf(80, 8080, 8000, 8008, 8888)) {
                                s.getOutputStream().write("HEAD / HTTP/1.0\r\nHost: $host\r\n\r\n".toByteArray())
                            }
                            val buf = ByteArray(256)
                            val n = s.getInputStream().read(buf)
                            if (n > 0) banner = String(buf, 0, n, Charsets.ISO_8859_1).replace(Regex("[^\\x20-\\x7E\\n]"), "").trim().take(160)
                        } catch (_: Exception) {}
                    }
                    PortResult(host, port, true, ms, banner = banner)
                }
            } catch (e: Exception) {
                PortResult(host, port, false, (System.nanoTime() - start) / 1_000_000, e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
            }
        }

    suspend fun http(url: String, method: String = "GET", timeoutMs: Int = 10000): HttpResult = withContext(Dispatchers.IO) {
        val u = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val start = System.nanoTime()
        try {
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
            conn.requestMethod = method
            conn.setRequestProperty("User-Agent", "SysAdminMobilePro/1.0")
            val code = conn.responseCode
            val ms = (System.nanoTime() - start) / 1_000_000
            val headers = conn.headerFields.filterKeys { it != null }.mapValues { it.value.joinToString("; ") }
            val proto: String? = null
            val cipher: String? = (conn as? HttpsURLConnection)?.let { try { it.cipherSuite } catch (_: Exception) { null } }
            val r = HttpResult(u, code, conn.responseMessage ?: "", ms, headers, proto, cipher, redirect = conn.getHeaderField("Location"))
            conn.disconnect()
            r
        } catch (e: Exception) {
            HttpResult(u, -1, "", (System.nanoTime() - start) / 1_000_000, emptyMap(), error = e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }

    private val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    })

    private fun certInfo(c: X509Certificate): CertInfo {
        val keySize = when (val k = c.publicKey) {
            is RSAPublicKey -> k.modulus.bitLength()
            is ECPublicKey -> k.params.order.bitLength()
            else -> 0
        }
        val sans = try { c.subjectAlternativeNames?.mapNotNull { it.getOrNull(1)?.toString() } ?: emptyList() } catch (_: Exception) { emptyList() }
        val fp = MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }
        return CertInfo(c.subjectX500Principal.name, c.issuerX500Principal.name, c.notBefore.time, c.notAfter.time,
            c.serialNumber.toString(16), c.sigAlgName, c.publicKey.algorithm, keySize, sans, fp)
    }

    private fun matchesHost(host: String, cert: CertInfo): Boolean {
        val names = cert.sans.ifEmpty { listOf(Regex("CN=([^,]+)").find(cert.subject)?.groupValues?.get(1) ?: "") }
        return names.any { n ->
            n.equals(host, true) || (n.startsWith("*.") && host.endsWith(n.substring(1), true) &&
                host.count { it == '.' } == n.count { it == '.' })
        }
    }

    /** Validates the certificate chain with the system trust store and probes supported TLS versions. */
    suspend fun sslCheck(host: String, port: Int = 443, probeProtocols: Boolean = true): SslResult = withContext(Dispatchers.IO) {
        var trusted = true
        var trustError: String? = null
        var proto: String? = null
        var cipher: String? = null
        var chain: List<CertInfo> = emptyList()
        try {
            val f = SSLSocketFactory.getDefault() as SSLSocketFactory
            (f.createSocket() as SSLSocket).use { s ->
                s.connect(InetSocketAddress(host, port), 8000); s.soTimeout = 8000
                s.startHandshake()
                proto = s.session.protocol; cipher = s.session.cipherSuite
                chain = s.session.peerCertificates.filterIsInstance<X509Certificate>().map { certInfo(it) }
            }
        } catch (e: Exception) {
            trusted = false
            trustError = e.message ?: e.javaClass.simpleName
            // Inspection-only retry to display the chain of an untrusted server. Never used for data transfer.
            try {
                val ctx = SSLContext.getInstance("TLS"); ctx.init(null, trustAll, null)
                (ctx.socketFactory.createSocket() as SSLSocket).use { s ->
                    s.connect(InetSocketAddress(host, port), 8000); s.soTimeout = 8000
                    s.startHandshake()
                    proto = s.session.protocol; cipher = s.session.cipherSuite
                    chain = s.session.peerCertificates.filterIsInstance<X509Certificate>().map { certInfo(it) }
                }
            } catch (e2: Exception) {
                return@withContext SslResult(host, port, false, trustError, false, error = e2.message ?: e2.javaClass.simpleName)
            }
        }
        val support = mutableMapOf<String, String>()
        if (probeProtocols) {
            val ctx = SSLContext.getInstance("TLS"); ctx.init(null, trustAll, null)
            for (p in listOf("TLSv1", "TLSv1.1", "TLSv1.2", "TLSv1.3")) {
                support[p] = try {
                    (ctx.socketFactory.createSocket() as SSLSocket).use { s ->
                        if (p !in s.supportedProtocols) return@use "untestable"
                        s.enabledProtocols = arrayOf(p)
                        s.connect(InetSocketAddress(host, port), 5000); s.soTimeout = 5000
                        s.startHandshake(); "enabled"
                    }
                } catch (_: Exception) { "disabled" }
            }
        }
        val leaf = chain.firstOrNull()
        SslResult(host, port, trusted, trustError, leaf?.let { matchesHost(host, it) } ?: false, proto, cipher, chain, support)
    }

    suspend fun publicIp(): Map<String, String> = withContext(Dispatchers.IO) {
        val out = linkedMapOf<String, String>()
        for ((label, url) in listOf("IPv4" to "https://api.ipify.org", "IPv6 / preferred" to "https://api64.ipify.org")) {
            out[label] = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 6000; c.readTimeout = 6000
                c.inputStream.bufferedReader().readText().trim().also { c.disconnect() }
            } catch (e: Exception) { "unavailable" }
        }
        out
    }

    fun localInfo(context: Context): LocalNetInfo {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val lp = net?.let { cm.getLinkProperties(it) }
        val transport = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            else -> "Other"
        }
        val ifaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.map { ni ->
                ni.name + ": " + ni.interfaceAddresses.joinToString(", ") { "${it.address.hostAddress?.substringBefore('%')}/${it.networkPrefixLength}" }
            }
        } catch (_: Exception) { emptyList() }
        return LocalNetInfo(
            transport, lp?.interfaceName,
            lp?.linkAddresses?.map { it.toString() } ?: emptyList(),
            lp?.routes?.filter { it.isDefaultRoute }?.mapNotNull { it.gateway?.hostAddress } ?: emptyList(),
            lp?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList(),
            ifaces,
        )
    }

    fun systemDns(context: Context): List<String> = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetwork?.let { cm.getLinkProperties(it) }?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()
    } catch (_: Exception) { emptyList() }
}
