package desk.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

data class Host(
    val ip: String, val mac: String? = null, val hostname: String? = null, val vendor: String? = null,
    val latencyMs: Long? = null, val source: String = "arp",
)

object Discovery {

    // ---------------------------------------------------------------- ARP sweep

    /** Pings every address in the subnet of [iface] and reads the ARP table to collect reachable hosts. */
    suspend fun arpSweep(iface: NetworkInterface, onFound: (Host) -> Unit, concurrency: Int = 64, timeoutMs: Int = 400): List<Host> = coroutineScope {
        val v4 = iface.interfaceAddresses.firstOrNull { it.address is Inet4Address } ?: return@coroutineScope emptyList()
        val mask = v4.networkPrefixLength.toInt()
        val base = (v4.address as Inet4Address).address
        val baseInt = base[0].toInt().and(0xFF).shl(24) or base[1].toInt().and(0xFF).shl(16) or base[2].toInt().and(0xFF).shl(8) or base[3].toInt().and(0xFF)
        val hostBits = 32 - mask
        if (hostBits !in 2..20) return@coroutineScope emptyList() // very small or huge subnets: skip
        val network = baseInt and ((-1) shl hostBits)
        val size = 1 shl hostBits
        val sem = kotlinx.coroutines.sync.Semaphore(concurrency)
        val ipsSelf = iface.inetAddresses.toList().mapNotNull { it.hostAddress?.substringBefore('%') }.toSet()
        (1 until size - 1).map { h ->
            async(Dispatchers.IO) {
                sem.acquire()
                try {
                    val ipInt = network + h
                    val bytes = byteArrayOf((ipInt shr 24).toByte(), (ipInt shr 16).toByte(), (ipInt shr 8).toByte(), ipInt.toByte())
                    val addr = InetAddress.getByAddress(bytes)
                    val t0 = System.nanoTime()
                    val reach = try { addr.isReachable(timeoutMs) } catch (_: Exception) { false }
                    val dt = (System.nanoTime() - t0) / 1_000_000
                    if (reach || addr.hostAddress !in ipsSelf) {
                        val h0 = Host(addr.hostAddress, latencyMs = if (reach) dt else null, source = "ping")
                        if (reach) onFound(h0)
                    }
                } finally { sem.release() }
            }
        }.awaitAll()
        // Now parse the system ARP table for MACs and hostnames
        val table = readArpTable()
        val out = table.filter { (it.ip.startsWith(v4.address.hostAddress.substringBeforeLast('.') + ".")) }
        out.forEach { onFound(it) }
        out
    }

    /** Reads `arp -a` and returns the discovered host rows. */
    fun readArpTable(): List<Host> {
        val out = mutableListOf<Host>()
        try {
            val p = ProcessBuilder(if (System.getProperty("os.name").startsWith("Windows")) listOf("arp", "-a") else listOf("arp", "-an"))
                .redirectErrorStream(true).start()
            p.inputStream.bufferedReader().forEachLine { line ->
                val m = Regex("\\b(\\d+\\.\\d+\\.\\d+\\.\\d+)\\b.*?\\b([0-9A-Fa-f]{2}[-:][0-9A-Fa-f]{2}[-:][0-9A-Fa-f]{2}[-:][0-9A-Fa-f]{2}[-:][0-9A-Fa-f]{2}[-:][0-9A-Fa-f]{2})\\b").find(line)
                if (m != null) {
                    val ip = m.groupValues[1]; val mac = m.groupValues[2].replace('-', ':').uppercase()
                    if (!mac.startsWith("FF:FF:FF") && !mac.startsWith("00:00:00") && !mac.startsWith("01:00:5E") && !mac.startsWith("33:33"))
                        out += Host(ip, mac = mac, vendor = OuiDb.lookup(mac), source = "arp")
                }
            }
            p.waitFor()
        } catch (_: Exception) {}
        return out.distinctBy { it.ip }
    }

    // ---------------------------------------------------------------- DHCP

    data class DhcpServer(val ip: String, val mac: String?, val offered: String?, val leaseSec: Int?, val router: String?, val dns: List<String>)

    /** Sends DHCPDISCOVER on every connected interface and listens briefly for OFFERs. */
    suspend fun discoverDhcp(timeoutMs: Int = 3000): List<DhcpServer> = withContext(Dispatchers.IO) {
        val out = ConcurrentHashMap<String, DhcpServer>()
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && it.hardwareAddress != null }.forEach { nic ->
            val mac = nic.hardwareAddress
            val xid = (System.nanoTime() and 0xFFFFFFFFL).toInt()
            val sock = runCatching {
                DatagramSocket(68).apply { broadcast = true; soTimeout = 300; reuseAddress = true }
            }.getOrElse { return@forEach } // port 68 usually taken by Windows DHCP client
            try {
                val pkt = buildDiscover(xid, mac)
                sock.send(DatagramPacket(pkt, pkt.size, InetAddress.getByName("255.255.255.255"), 67))
                val buf = ByteArray(1500); val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    val dp = DatagramPacket(buf, buf.size)
                    try { sock.receive(dp) } catch (_: Exception) { continue }
                    val s = parseOffer(buf, dp.length, xid) ?: continue
                    out[s.ip] = s
                }
            } catch (_: Exception) {} finally { runCatching { sock.close() } }
        }
        out.values.toList()
    }

    private fun buildDiscover(xid: Int, mac: ByteArray): ByteArray {
        val b = ByteArray(300); var i = 0
        b[i++] = 1; b[i++] = 1; b[i++] = 6; b[i++] = 0 // op, htype, hlen, hops
        b[i++] = (xid shr 24).toByte(); b[i++] = (xid shr 16).toByte(); b[i++] = (xid shr 8).toByte(); b[i++] = xid.toByte()
        b[i++] = 0; b[i++] = 0 // secs
        b[i++] = 0x80.toByte(); b[i++] = 0 // flags: broadcast
        i += 16 // ciaddr, yiaddr, siaddr, giaddr
        System.arraycopy(mac, 0, b, i, mac.size.coerceAtMost(6)); i += 16 // chaddr
        i += 64 + 128 // sname, file
        // magic cookie
        b[i++] = 99; b[i++] = 130.toByte(); b[i++] = 83; b[i++] = 99
        // DHCP Message Type = DISCOVER
        b[i++] = 53; b[i++] = 1; b[i++] = 1
        // Parameter Request List
        b[i++] = 55; b[i++] = 4; b[i++] = 1; b[i++] = 3; b[i++] = 6; b[i++] = 51
        // End
        b[i++] = 255.toByte()
        return b.copyOf(i)
    }

    private fun parseOffer(b: ByteArray, len: Int, xid: Int): DhcpServer? {
        if (len < 240 || b[0].toInt() != 2) return null
        val rxid = (b[4].toInt() and 0xFF shl 24) or (b[5].toInt() and 0xFF shl 16) or (b[6].toInt() and 0xFF shl 8) or (b[7].toInt() and 0xFF)
        if (rxid != xid) return null
        val yi = InetAddress.getByAddress(b.copyOfRange(16, 20)).hostAddress
        var i = 240; var server: String? = null; var lease: Int? = null; var router: String? = null
        val dns = mutableListOf<String>(); var mac: String? = null
        while (i < len) {
            val op = b[i].toInt() and 0xFF; if (op == 255) break; if (op == 0) { i++; continue }
            val ln = b[i + 1].toInt() and 0xFF; val data = b.copyOfRange(i + 2, i + 2 + ln); i += 2 + ln
            when (op) {
                54 -> server = InetAddress.getByAddress(data).hostAddress
                51 -> lease = ((data[0].toInt() and 0xFF) shl 24) or ((data[1].toInt() and 0xFF) shl 16) or ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
                3 -> router = InetAddress.getByAddress(data.copyOfRange(0, 4)).hostAddress
                6 -> (data.indices step 4).forEach { if (it + 4 <= data.size) dns += InetAddress.getByAddress(data.copyOfRange(it, it + 4)).hostAddress }
            }
        }
        // chaddr for the server MAC: not reliable from OFFER, we use raw mac if available
        mac = b.copyOfRange(28, 34).joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        return DhcpServer(server ?: yi, mac, yi, lease, router, dns)
    }

    // ---------------------------------------------------------------- mDNS

    data class MdnsRecord(val service: String, val name: String, val ip: String?, val port: Int?, val info: String)

    /** Sends an mDNS query for a few common service types and collects answers for a short window. */
    suspend fun mdnsDiscover(timeoutMs: Int = 3500): List<MdnsRecord> = withContext(Dispatchers.IO) {
        val services = listOf("_services._dns-sd._udp.local", "_http._tcp.local", "_printer._tcp.local", "_ipp._tcp.local",
            "_smb._tcp.local", "_ssh._tcp.local", "_workstation._tcp.local", "_airplay._tcp.local", "_googlecast._tcp.local")
        val out = ConcurrentHashMap<String, MdnsRecord>()
        val group = InetAddress.getByName("224.0.0.251")
        val sock = runCatching { java.net.MulticastSocket(0).apply { soTimeout = 400; timeToLive = 1 } }.getOrElse { return@withContext emptyList() }
        try {
            services.forEach { svc -> runCatching { sock.send(DatagramPacket(buildMdnsQuery(svc), buildMdnsQuery(svc).size, group, 5353)) } }
            val buf = ByteArray(2048); val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val dp = DatagramPacket(buf, buf.size)
                try { sock.receive(dp) } catch (_: Exception) { continue }
                parseMdnsReply(buf, dp.length).forEach { out[it.service + "|" + it.name] = it }
            }
        } finally { runCatching { sock.close() } }
        out.values.toList()
    }

    private fun buildMdnsQuery(name: String): ByteArray {
        val baos = java.io.ByteArrayOutputStream()
        val d = java.io.DataOutputStream(baos)
        d.writeShort(0); d.writeShort(0); d.writeShort(1); d.writeShort(0); d.writeShort(0); d.writeShort(0) // id, flags, qd=1
        name.split(".").forEach { lab -> d.writeByte(lab.length); d.write(lab.toByteArray()) }
        d.writeByte(0); d.writeShort(12); d.writeShort(1) // QTYPE=PTR, QCLASS=IN
        return baos.toByteArray()
    }

    private fun parseMdnsReply(buf: ByteArray, len: Int): List<MdnsRecord> {
        val out = mutableListOf<MdnsRecord>()
        try {
            val d = java.io.DataInputStream(java.io.ByteArrayInputStream(buf, 0, len))
            d.readUnsignedShort(); val flags = d.readUnsignedShort()
            if (flags and 0x8000 == 0) return emptyList()
            val qd = d.readUnsignedShort(); val an = d.readUnsignedShort()
            d.readUnsignedShort(); d.readUnsignedShort() // ns, ar
            fun readName(off: IntArray): String {
                val sb = StringBuilder(); var i = off[0]; val jumps = HashSet<Int>()
                while (i < len) {
                    val b = buf[i].toInt() and 0xFF; if (b == 0) { i++; break }
                    if (b and 0xC0 == 0xC0) {
                        val ptr = ((b and 0x3F) shl 8) or (buf[i + 1].toInt() and 0xFF); i += 2
                        if (ptr in jumps) break; jumps += ptr
                        val sub = IntArray(1) { ptr }; sb.append(readName(sub)); break
                    } else { if (sb.isNotEmpty()) sb.append('.'); sb.append(String(buf, i + 1, b)); i += 1 + b }
                }
                off[0] = i; return sb.toString()
            }
            val off = intArrayOf(12)
            repeat(qd) { readName(off); off[0] += 4 } // skip questions
            repeat(an) {
                val name = readName(off); if (off[0] + 10 > len) return@repeat
                val type = ((buf[off[0]].toInt() and 0xFF) shl 8) or (buf[off[0] + 1].toInt() and 0xFF)
                off[0] += 10; val rd = ((buf[off[0] - 2].toInt() and 0xFF) shl 8) or (buf[off[0] - 1].toInt() and 0xFF)
                val rdStart = off[0]
                when (type) {
                    12 -> { val target = readName(intArrayOf(rdStart)); out += MdnsRecord(name, target, null, null, "PTR → $target") }
                    1 -> if (rd == 4) { val ip = buf.copyOfRange(rdStart, rdStart + 4).joinToString(".") { (it.toInt() and 0xFF).toString() }; out += MdnsRecord("host", name, ip, null, "A $ip") }
                    28 -> if (rd == 16) {
                        val ip = (0 until 8).joinToString(":") { "%x".format(((buf[rdStart + it * 2].toInt() and 0xFF) shl 8) or (buf[rdStart + it * 2 + 1].toInt() and 0xFF)) }
                        out += MdnsRecord("host6", name, ip, null, "AAAA $ip")
                    }
                    33 -> {
                        val port = ((buf[rdStart + 4].toInt() and 0xFF) shl 8) or (buf[rdStart + 5].toInt() and 0xFF)
                        val target = readName(intArrayOf(rdStart + 6)); out += MdnsRecord(name, target, null, port, "SRV :$port on $target")
                    }
                    16 -> {
                        val txt = StringBuilder(); var p = rdStart
                        while (p < rdStart + rd) { val l = buf[p].toInt() and 0xFF; if (txt.isNotEmpty()) txt.append(' '); txt.append(String(buf, p + 1, l)); p += 1 + l }
                        out += MdnsRecord(name, "TXT", null, null, txt.toString())
                    }
                }
                off[0] = rdStart + rd
            }
        } catch (_: Exception) {}
        return out
    }
}

/** Small IEEE OUI database for the most common vendors. Extend as needed. */
object OuiDb {
    private val map = mapOf(
        "00:1A:11" to "Google", "F4:F5:D8" to "Google", "00:50:56" to "VMware", "00:0C:29" to "VMware",
        "00:1C:14" to "VMware", "00:03:FF" to "Microsoft", "00:15:5D" to "Microsoft (Hyper-V)",
        "00:17:FA" to "Microsoft", "A0:36:BC" to "Microsoft", "60:45:BD" to "Microsoft",
        "00:50:C2" to "IEEE Reg", "00:04:96" to "Extreme", "00:1B:21" to "Intel", "00:1C:B3" to "Apple",
        "A4:83:E7" to "Apple", "E0:AC:CB" to "Apple", "00:1E:C2" to "Apple", "F0:F6:1C" to "Apple",
        "00:0A:95" to "Apple", "00:17:F2" to "Apple", "FC:E9:98" to "Apple",
        "08:00:27" to "VirtualBox", "52:54:00" to "QEMU/KVM", "00:0D:3A" to "Microsoft", "00:50:F2" to "Microsoft",
        "7C:ED:8D" to "Microsoft Surface", "00:0C:42" to "Routerboard (MikroTik)",
        "00:04:0F" to "Netgear", "00:14:6C" to "Netgear", "20:0C:C8" to "Netgear", "9C:3D:CF" to "Netgear",
        "E0:46:9A" to "Netgear", "B0:B9:8A" to "Netgear", "28:C6:8E" to "Netgear",
        "00:1B:54" to "Cisco", "00:12:80" to "Cisco", "00:1D:70" to "Cisco", "C8:9C:1D" to "Cisco", "C4:71:FE" to "Cisco",
        "00:0F:F8" to "Cisco", "28:6F:7F" to "Cisco", "70:DB:98" to "Cisco", "F0:7F:06" to "Cisco", "E8:04:62" to "Cisco",
        "00:1F:9D" to "Cisco", "00:21:D8" to "Cisco", "00:25:84" to "Cisco", "6C:FA:89" to "Cisco", "7C:AD:74" to "Cisco",
        "00:09:0F" to "Fortinet", "70:4C:A5" to "Fortinet", "90:6C:AC" to "Fortinet",
        "00:1A:1E" to "Aruba", "6C:F3:7F" to "Aruba", "94:B4:0F" to "Aruba", "D8:C7:C8" to "Aruba",
        "20:4C:03" to "Aruba", "F0:5C:19" to "Aruba", "00:0B:86" to "Aruba",
        "00:25:9E" to "Huawei", "00:9A:CD" to "Huawei", "28:6E:D4" to "Huawei", "54:89:98" to "Huawei",
        "70:7B:E8" to "Huawei", "80:FB:06" to "Huawei", "C4:07:2F" to "Huawei", "D4:B1:10" to "Huawei",
        "E8:4D:D0" to "Huawei", "F8:98:B9" to "Huawei", "94:77:2B" to "Huawei", "48:46:C1" to "Huawei",
        "00:1C:B0" to "Juniper", "00:A0:A5" to "Juniper", "2C:21:72" to "Juniper", "40:B4:F0" to "Juniper",
        "00:19:2F" to "Cisco-Linksys", "00:1E:E5" to "Cisco", "00:17:95" to "Cisco", "00:18:19" to "Cisco",
        "00:0F:6D" to "Microsoft", "AC:22:0B" to "Asus", "E0:3F:49" to "Asus", "FC:34:97" to "Asus",
        "00:13:3B" to "Speed Dragon", "B8:27:EB" to "Raspberry Pi", "DC:A6:32" to "Raspberry Pi", "E4:5F:01" to "Raspberry Pi",
        "D8:3A:DD" to "Raspberry Pi", "28:CD:C1" to "Raspberry Pi",
        "00:60:40" to "Siemens", "08:00:06" to "Siemens", "00:1F:F8" to "Siemens", "F0:D4:15" to "Intel",
        "00:1A:A0" to "Dell", "00:14:22" to "Dell", "00:24:E8" to "Dell", "00:1E:C9" to "Dell",
        "00:21:9B" to "Dell", "D4:BE:D9" to "Dell", "D0:67:E5" to "Dell", "F0:1F:AF" to "Dell",
        "00:13:72" to "Dell", "18:03:73" to "Dell",
        "00:03:93" to "HP", "00:0A:7A" to "HP", "00:0E:7F" to "HP", "00:10:83" to "HP", "00:11:0A" to "HP",
        "00:12:79" to "HP", "00:14:38" to "HP", "00:15:60" to "HP", "00:16:35" to "HP", "00:17:A4" to "HP",
        "00:18:71" to "HP", "00:19:BB" to "HP", "00:1A:4B" to "HP", "00:1B:78" to "HP", "00:1C:C4" to "HP",
        "00:1E:0B" to "HP", "00:1F:29" to "HP", "00:21:5A" to "HP", "00:22:64" to "HP", "00:23:7D" to "HP",
        "00:25:B3" to "HP", "00:26:55" to "HP", "00:2A:A4" to "HP", "28:92:4A" to "HP", "3C:4A:92" to "HP",
    )
    fun lookup(mac: String): String? {
        val prefix = mac.replace('-', ':').uppercase().split(':').take(3).joinToString(":")
        return map[prefix]
    }
}
