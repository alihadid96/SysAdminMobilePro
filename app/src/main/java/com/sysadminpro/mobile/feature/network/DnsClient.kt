package com.sysadminpro.mobile.feature.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.random.Random

@Serializable
data class DnsRecord(val name: String, val type: String, val ttl: Long, val data: String)

@Serializable
data class DnsResponse(
    val query: String, val type: String, val server: String, val rcode: String, val authenticated: Boolean,
    val truncated: Boolean, val timeMs: Long, val answers: List<DnsRecord>, val authority: List<DnsRecord>,
    val error: String? = null,
)

/** Minimal RFC 1035 DNS client (UDP with TCP fallback, EDNS0 + DO bit). */
object DnsClient {
    val TYPES = linkedMapOf(
        "A" to 1, "NS" to 2, "CNAME" to 5, "SOA" to 6, "PTR" to 12, "MX" to 15, "TXT" to 16,
        "AAAA" to 28, "SRV" to 33, "DS" to 43, "RRSIG" to 46, "DNSKEY" to 48, "CAA" to 257,
    )
    private val TYPE_NAMES = TYPES.entries.associate { it.value to it.key }
    private val RCODES = mapOf(0 to "NOERROR", 1 to "FORMERR", 2 to "SERVFAIL", 3 to "NXDOMAIN", 4 to "NOTIMP", 5 to "REFUSED")

    fun reverseName(ip: String): String {
        val addr = InetAddress.getByName(ip)
        val b = addr.address
        return if (b.size == 4) b.reversed().joinToString(".") { (it.toInt() and 0xFF).toString() } + ".in-addr.arpa"
        else b.joinToString("") { "%02x".format(it) }.reversed().toCharArray().joinToString(".") + ".ip6.arpa"
    }

    private fun buildQuery(id: Int, name: String, type: Int, dnssec: Boolean): ByteArray {
        val bos = ByteArrayOutputStream()
        val out = DataOutputStream(bos)
        out.writeShort(id)
        out.writeShort(0x0100 or if (dnssec) 0x0020 else 0) // RD (+AD request)
        out.writeShort(1); out.writeShort(0); out.writeShort(0); out.writeShort(1)
        for (label in name.trimEnd('.').split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size <= 63) { "Label too long" }
            out.writeByte(bytes.size); out.write(bytes)
        }
        out.writeByte(0)
        out.writeShort(type); out.writeShort(1)
        // EDNS0 OPT
        out.writeByte(0); out.writeShort(41); out.writeShort(4096)
        out.writeInt(if (dnssec) 0x00008000 else 0); out.writeShort(0)
        return bos.toByteArray()
    }

    suspend fun query(name: String, typeName: String, server: String, dnssec: Boolean = true, timeoutMs: Int = 4000): DnsResponse =
        withContext(Dispatchers.IO) {
            val type = TYPES[typeName] ?: 1
            val qname = if (typeName == "PTR" && (name.contains(':') || name.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")))) reverseName(name) else name
            val id = Random.nextInt(0, 65535)
            val q = buildQuery(id, qname, type, dnssec)
            val start = System.nanoTime()
            try {
                val addr = InetAddress.getByName(server)
                var resp: ByteArray = DatagramSocket().use { sock ->
                    sock.soTimeout = timeoutMs
                    sock.send(DatagramPacket(q, q.size, addr, 53))
                    val buf = ByteArray(4096)
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    buf.copyOf(pkt.length)
                }
                if ((resp[2].toInt() and 0x02) != 0) resp = tcpQuery(q, addr, timeoutMs)
                parse(resp, id, qname, typeName, server, (System.nanoTime() - start) / 1_000_000)
            } catch (e: Exception) {
                DnsResponse(qname, typeName, server, "ERROR", false, false, (System.nanoTime() - start) / 1_000_000,
                    emptyList(), emptyList(), e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
            }
        }

    private fun tcpQuery(q: ByteArray, addr: InetAddress, timeoutMs: Int): ByteArray {
        Socket().use { s ->
            s.connect(InetSocketAddress(addr, 53), timeoutMs); s.soTimeout = timeoutMs
            val out = DataOutputStream(s.getOutputStream())
            out.writeShort(q.size); out.write(q); out.flush()
            val inp = DataInputStream(s.getInputStream())
            val len = inp.readUnsignedShort()
            val b = ByteArray(len); inp.readFully(b); return b
        }
    }

    private class Reader(val b: ByteArray) {
        var p = 0
        fun u8() = b[p++].toInt() and 0xFF
        fun u16() = (u8() shl 8) or u8()
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
        fun name(): String {
            val labels = mutableListOf<String>()
            var pos = p
            var jumped = false
            var guard = 0
            while (guard++ < 128) {
                val len = b[pos].toInt() and 0xFF
                if (len == 0) { pos++; break }
                if (len and 0xC0 == 0xC0) {
                    val ptr = ((len and 0x3F) shl 8) or (b[pos + 1].toInt() and 0xFF)
                    if (!jumped) p = pos + 2
                    jumped = true
                    pos = ptr
                    continue
                }
                labels += String(b, pos + 1, len, Charsets.ISO_8859_1)
                pos += len + 1
            }
            if (!jumped) p = pos
            return labels.joinToString(".").ifEmpty { "." }
        }
    }

    private fun parse(b: ByteArray, id: Int, qname: String, typeName: String, server: String, ms: Long): DnsResponse {
        val r = Reader(b)
        val rid = r.u16()
        require(rid == id) { "Response ID mismatch" }
        val flags = r.u16()
        val qd = r.u16(); val an = r.u16(); val ns = r.u16(); r.u16()
        repeat(qd) { r.name(); r.u16(); r.u16() }
        fun records(n: Int): List<DnsRecord> = (0 until n).map {
            val name = r.name(); val t = r.u16(); r.u16(); val ttl = r.u32(); val len = r.u16()
            val start = r.p
            val data = rdata(b, r, t, len)
            r.p = start + len
            DnsRecord(name, TYPE_NAMES[t] ?: "TYPE$t", ttl, data)
        }
        val answers = records(an)
        val auth = records(ns)
        return DnsResponse(qname, typeName, server, RCODES[flags and 0xF] ?: "RCODE${flags and 0xF}",
            (flags and 0x0020) != 0, (flags and 0x0200) != 0, ms, answers, auth)
    }

    private fun rdata(b: ByteArray, r: Reader, t: Int, len: Int): String {
        val start = r.p
        return when (t) {
            1 -> InetAddress.getByAddress(b.copyOfRange(start, start + 4)).hostAddress ?: ""
            28 -> InetAddress.getByAddress(b.copyOfRange(start, start + 16)).hostAddress ?: ""
            2, 5, 12 -> r.name()
            15 -> { val pref = r.u16(); "$pref ${r.name()}" }
            16 -> {
                val parts = mutableListOf<String>()
                var p = start
                while (p < start + len) { val l = b[p].toInt() and 0xFF; parts += String(b, p + 1, l, Charsets.UTF_8); p += l + 1 }
                parts.joinToString("") { it }
            }
            6 -> {
                val mname = r.name(); val rname = r.name()
                "$mname $rname serial=${r.u32()} refresh=${r.u32()} retry=${r.u32()} expire=${r.u32()} min=${r.u32()}"
            }
            33 -> { val pr = r.u16(); val w = r.u16(); val port = r.u16(); "$pr $w $port ${r.name()}" }
            257 -> {
                val flags = r.u8(); val tl = r.u8()
                val tag = String(b, r.p, tl, Charsets.US_ASCII)
                val value = String(b, r.p + tl, len - 2 - tl, Charsets.UTF_8)
                "$flags $tag \"$value\""
            }
            48 -> { val flags = r.u16(); val proto = r.u8(); val alg = r.u8(); "flags=$flags protocol=$proto algorithm=$alg (${len - 4} byte key)" }
            43 -> { val tag = r.u16(); val alg = r.u8(); val dt = r.u8(); "keytag=$tag algorithm=$alg digest=$dt" }
            46 -> { val covered = r.u16(); val alg = r.u8(); "covers=${TYPE_NAMES[covered] ?: covered} algorithm=$alg" }
            else -> b.copyOfRange(start, start + len).joinToString("") { "%02x".format(it) }
        }
    }
}
