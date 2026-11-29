package com.sysadminpro.mobile.feature.network

import android.content.Context
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sysadminpro.mobile.core.util.AppPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/** iphlpapi.dll ICMP functions (no administrator rights needed). */
@Suppress("FunctionName")
interface IpHlpApi : Library {
    fun IcmpCreateFile(): Pointer?
    fun Icmp6CreateFile(): Pointer?
    fun IcmpCloseHandle(h: Pointer?): Boolean
    fun IcmpSendEcho(h: Pointer?, dest: Int, data: Pointer?, size: Short, options: Pointer?, reply: Pointer?, replySize: Int, timeout: Int): Int
    fun Icmp6SendEcho2(h: Pointer?, event: Pointer?, apc: Pointer?, ctx: Pointer?, src: Pointer?, dst: Pointer?, data: Pointer?, size: Short,
                       options: Pointer?, reply: Pointer?, replySize: Int, timeout: Int): Int
    fun Icmp6ParseReplies(reply: Pointer?, replySize: Int): Int

    companion object { val I: IpHlpApi by lazy { Native.load("iphlpapi", IpHlpApi::class.java) } }
}

/** Result of one echo: responder address, ICMP status (0 success, 11013 TTL expired), round-trip in ms. */
data class EchoResult(val from: String?, val status: Int, val rttMs: Double?)

/**
 * Windows ICMP backend using IcmpSendEcho / Icmp6SendEcho2: locale-independent ping, traceroute and MTR.
 */
object WindowsIcmp : IcmpBackend {
    const val IP_SUCCESS = 0
    const val IP_TTL_EXPIRED_TRANSIT = 11013
    const val IP_REQ_TIMED_OUT = 11010

    fun echo(addr: InetAddress, ttl: Int?, timeoutMs: Int, payload: Int = 32): EchoResult {
        val api = IpHlpApi.I
        val data = Memory(payload.toLong()).also { m -> for (i in 0 until payload) m.setByte(i.toLong(), ('a'.code + i % 23).toByte()) }
        val opts: Pointer? = ttl?.let { Memory(16).also { o -> o.clear(); o.setByte(0, it.coerceIn(1, 255).toByte()) } }
        val reply = Memory(4096).also { it.clear() }
        return if (addr is Inet6Address) {
            val h = api.Icmp6CreateFile() ?: return EchoResult(null, -1, null)
            try {
                val src = Memory(28).also { it.clear(); it.setShort(0, 23) }
                val dst = Memory(28).also { it.clear(); it.setShort(0, 23); it.write(8, addr.address, 0, 16); it.setInt(24, addr.scopeId) }
                api.Icmp6SendEcho2(h, null, null, null, src, dst, data, payload.toShort(), opts, reply, 4096, timeoutMs)
                val n = api.Icmp6ParseReplies(reply, 4096)
                // ICMPV6_ECHO_REPLY (packed): IPV6_ADDRESS_EX { port u16; flowinfo u32; addr u16[8]; scope u32 } then Status, RoundTripTime
                val status = reply.getInt(26)
                val rtt = reply.getInt(30)
                if (n == 0 && status == 0) return EchoResult(null, IP_REQ_TIMED_OUT, null)
                val from = InetAddress.getByAddress(reply.getByteArray(6, 16)).hostAddress
                EchoResult(from, status, if (status == IP_SUCCESS) rtt.toDouble() else null)
            } finally { api.IcmpCloseHandle(h) }
        } else {
            val h = api.IcmpCreateFile() ?: return EchoResult(null, -1, null)
            try {
                val b = addr.address
                val ip = (b[0].toInt() and 255) or ((b[1].toInt() and 255) shl 8) or ((b[2].toInt() and 255) shl 16) or ((b[3].toInt() and 255) shl 24)
                val n = api.IcmpSendEcho(h, ip, data, payload.toShort(), opts, reply, 4096, timeoutMs)
                // ICMP_ECHO_REPLY: Address u32 @0, Status u32 @4, RoundTripTime u32 @8
                val status = if (n == 0) Kernel32.INSTANCE.GetLastError().takeIf { it != 0 }?.let { e -> if (reply.getInt(4) != 0) reply.getInt(4) else e } ?: reply.getInt(4)
                else reply.getInt(4)
                val a = reply.getByteArray(0, 4)
                val from = if (a.any { it.toInt() != 0 }) InetAddress.getByAddress(a).hostAddress else null
                EchoResult(from, status, if (n > 0 && status == IP_SUCCESS) reply.getInt(8).toDouble() else null)
            } finally { api.IcmpCloseHandle(h) }
        }
    }

    private fun resolve(target: String, v6: Boolean): InetAddress {
        val all = InetAddress.getAllByName(target.removePrefix("[").removeSuffix("]"))
        return (if (v6) all.firstOrNull { it is Inet6Address } else all.firstOrNull { it is Inet4Address }) ?: all.first()
    }

    override fun ping(target: String, count: Int, interval: Double, timeoutSec: Int, v6: Boolean): Flow<PingEvent> = channelFlow {
        val addr = try { resolve(target, v6) } catch (e: Exception) {
            send(PingEvent.Line("ping: cannot resolve $target")); send(PingEvent.Done(2)); return@channelFlow
        }
        send(PingEvent.Line("PING $target (${addr.hostAddress}) 32 bytes of data"))
        val c = count.coerceIn(1, Limits.MAX_PING_COUNT)
        var received = 0
        for (seq in 1..c) {
            if (!isActive) break
            val start = System.currentTimeMillis()
            val r = echo(addr, null, timeoutSec.coerceIn(1, 30) * 1000)
            if (r.status == IP_SUCCESS && r.rttMs != null) {
                received++
                val line = "32 bytes from ${r.from ?: addr.hostAddress}: icmp_seq=$seq time=${r.rttMs.toInt()} ms"
                send(PingEvent.Line(line)); send(PingEvent.Reply(PingReply(seq, r.rttMs, null, line)))
            } else send(PingEvent.Line("Request timeout for icmp_seq $seq" + if (r.status !in listOf(IP_SUCCESS, IP_REQ_TIMED_OUT)) " (status ${r.status})" else ""))
            if (seq < c) delay(((interval.coerceAtLeast(Limits.MIN_PING_INTERVAL) * 1000).toLong() - (System.currentTimeMillis() - start)).coerceAtLeast(0))
        }
        send(PingEvent.Done(if (received > 0) 0 else 1))
    }.flowOn(Dispatchers.IO)

    override fun probe(target: String, ttl: Int?, v6: Boolean, timeoutSec: Int): Triple<String?, Boolean, Double?> = try {
        val addr = resolve(target, v6)
        val r = echo(addr, ttl, timeoutSec.coerceIn(1, 10) * 1000)
        when (r.status) {
            IP_SUCCESS -> Triple(r.from ?: addr.hostAddress, true, r.rttMs)
            IP_TTL_EXPIRED_TRANSIT -> Triple(r.from, false, null)
            else -> Triple(null, false, null)
        }
    } catch (_: Exception) { Triple(null, false, null) }
}

/** DNS servers configured in Windows (from `ipconfig /all`, falling back to the JDK resolver configuration). */
fun NetTools.systemDns(context: Context): List<String> = WindowsNet.dnsServers()

fun NetTools.localInfo(context: Context): LocalNetInfo = WindowsNet.localInfo()

object WindowsNet {
    private var cache: Pair<Long, String>? = null

    private fun ipconfig(): String {
        cache?.let { (at, out) -> if (System.currentTimeMillis() - at < 30_000) return out }
        val out = if (!AppPaths.isWindows) "" else try {
            val p = ProcessBuilder("ipconfig", "/all").redirectErrorStream(true).start()
            String(p.inputStream.readBytes(), charset("IBM437")).also { p.waitFor() }
        } catch (_: Exception) { "" }
        cache = System.currentTimeMillis() to out
        return out
    }

    private val ipRe = Regex("""\b(\d{1,3}(?:\.\d{1,3}){3}|[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{0,4}){2,7})(?:%\d+)?\b""")

    /** Addresses listed under the "DNS Servers" entry (and its continuation lines) of every adapter. */
    fun dnsServers(): List<String> {
        val out = ipconfig()
        val res = mutableListOf<String>()
        var inDns = false
        for (line in out.lines()) {
            val isKey = line.contains(" . . ") || line.contains(":") && line.trimStart().length < line.length && line.substringBefore(':').contains("  ")
            if (line.contains("DNS Servers", true) || line.contains("DNS-Server", true)) { inDns = true; ipRe.findAll(line.substringAfter(':')).forEach { res += it.value }; continue }
            if (inDns) {
                if (line.isBlank() || (isKey && line.contains(" . "))) { inDns = false; continue }
                ipRe.find(line.trim())?.let { if (line.trim().startsWith(it.value)) res += it.value } ?: run { inDns = false }
            }
        }
        return res.distinct().ifEmpty { listOf("1.1.1.1") }
    }

    fun gateways(): List<String> {
        val res = mutableListOf<String>()
        var inGw = false
        for (line in ipconfig().lines()) {
            if (line.contains("Default Gateway", true)) { inGw = true; ipRe.findAll(line.substringAfter(':')).forEach { res += it.value }; continue }
            if (inGw) { val m = ipRe.find(line.trim()); if (m != null && line.trim().startsWith(m.value)) res += m.value else inGw = false }
        }
        return res.distinct()
    }

    fun localInfo(): LocalNetInfo {
        val ifs = try { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback } } catch (_: Exception) { emptyList() }
        val primary = ifs.firstOrNull { ni -> ni.inetAddresses.toList().any { it is Inet4Address && !it.isLinkLocalAddress } }
        val transport = when {
            primary == null -> "Offline"
            primary.displayName.contains("wi-fi", true) || primary.displayName.contains("wireless", true) || primary.displayName.contains("wlan", true) -> "Wi-Fi"
            primary.displayName.contains("vpn", true) || primary.displayName.contains("tap", true) || primary.displayName.contains("wireguard", true) -> "VPN"
            else -> "Ethernet"
        }
        return LocalNetInfo(
            transport, primary?.displayName,
            primary?.interfaceAddresses?.map { "${it.address.hostAddress?.substringBefore('%')}/${it.networkPrefixLength}" }.orEmpty(),
            gateways(), dnsServers(),
            ifs.map { ni -> ni.displayName + ": " + ni.interfaceAddresses.joinToString(", ") { "${it.address.hostAddress?.substringBefore('%')}/${it.networkPrefixLength}" } },
        )
    }
}
