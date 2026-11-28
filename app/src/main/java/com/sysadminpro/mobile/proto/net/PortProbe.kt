package com.sysadminpro.mobile.proto.net

import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

enum class PortState(val label: String) {
    OPEN("Open"), CLOSED("Closed"), FILTERED("Filtered"), OPEN_FILTERED("Open|Filtered"), UNKNOWN("Unknown")
}

data class ProbeResult(
    val protocol: String, // TCP | UDP
    val host: String,
    val ip: String,
    val port: Int,
    val state: PortState,
    val timeMs: Long?,
    val detail: String,
    val service: String,
)

/** TCP connect and UDP probes for single ports or ranges against hosts the user is authorised to test. */
object PortProbe {
    const val MAX_PORTS = 4096

    val presets: Map<String, List<Int>> = linkedMapOf(
        "Web" to listOf(80, 443, 8080, 8443),
        "Remote access" to listOf(22, 23, 3389, 5900, 5901),
        "Mail" to listOf(25, 110, 143, 465, 587, 993, 995),
        "Databases" to listOf(1433, 1521, 3306, 5432, 6379, 27017, 9200),
        "Windows / AD" to listOf(53, 88, 135, 139, 389, 445, 636, 3268, 5985, 5986),
        "Infrastructure" to listOf(21, 53, 123, 161, 162, 514, 1812, 1813),
        "UDP common" to listOf(53, 67, 69, 123, 137, 161, 500, 514, 1900, 4500, 5353),
        "Top 100" to listOf(7, 9, 13, 21, 22, 23, 25, 26, 37, 53, 79, 80, 81, 88, 106, 110, 111, 113, 119, 135, 139, 143, 144, 179, 199,
            389, 427, 443, 444, 445, 465, 513, 514, 515, 543, 544, 548, 554, 587, 631, 646, 873, 990, 993, 995, 1025, 1026, 1027, 1028,
            1029, 1110, 1433, 1720, 1723, 1755, 1900, 2000, 2001, 2049, 2121, 2717, 3000, 3128, 3306, 3389, 3986, 4899, 5000, 5009, 5051,
            5060, 5101, 5190, 5357, 5432, 5631, 5666, 5800, 5900, 6000, 6001, 6646, 7070, 8000, 8008, 8009, 8080, 8081, 8443, 8888, 9100,
            9999, 10000, 32768, 49152, 49153, 49154, 49155, 49156, 49157),
    )

    private val tcpServices = mapOf(
        20 to "ftp-data", 21 to "ftp", 22 to "ssh", 23 to "telnet", 25 to "smtp", 53 to "dns", 80 to "http", 88 to "kerberos",
        110 to "pop3", 111 to "rpcbind", 135 to "msrpc", 139 to "netbios-ssn", 143 to "imap", 179 to "bgp", 389 to "ldap",
        443 to "https", 445 to "smb", 465 to "smtps", 514 to "shell", 587 to "submission", 636 to "ldaps", 993 to "imaps",
        995 to "pop3s", 1433 to "mssql", 1521 to "oracle", 2049 to "nfs", 3268 to "gc-ldap", 3306 to "mysql", 3389 to "rdp",
        5432 to "postgresql", 5900 to "vnc", 5901 to "vnc-1", 5985 to "winrm", 5986 to "winrm-https", 6379 to "redis",
        8080 to "http-alt", 8443 to "https-alt", 9200 to "elasticsearch", 27017 to "mongodb", 60001 to "mosh",
    )
    private val udpServices = mapOf(
        53 to "dns", 67 to "dhcp", 69 to "tftp", 123 to "ntp", 137 to "netbios-ns", 161 to "snmp", 162 to "snmptrap",
        500 to "isakmp", 514 to "syslog", 1812 to "radius", 1813 to "radius-acct", 1900 to "ssdp", 4500 to "ipsec-nat-t",
        5353 to "mdns", 60001 to "mosh",
    )

    fun service(port: Int, protocol: String) = (if (protocol == "UDP") udpServices[port] else tcpServices[port]) ?: ""

    /** Parses "22,80,443", "1-1024" or preset names; throws if empty or too large. */
    fun parsePorts(spec: String): List<Int> {
        val out = LinkedHashSet<Int>()
        for (raw in spec.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val preset = presets.entries.firstOrNull { it.key.equals(raw, true) }
            when {
                preset != null -> out += preset.value
                raw.contains('-') -> {
                    val (a, b) = raw.split('-', limit = 2).map { it.trim().toIntOrNull() ?: throw IllegalArgumentException("Bad range '$raw'") }
                    require(a in 1..65535 && b in 1..65535 && a <= b) { "Range '$raw' must be within 1–65535" }
                    require(b - a + 1 <= MAX_PORTS) { "Range '$raw' exceeds $MAX_PORTS ports" }
                    for (p in a..b) out += p
                }
                else -> { val p = raw.toIntOrNull() ?: throw IllegalArgumentException("Bad port '$raw'"); require(p in 1..65535) { "Port $p out of range" }; out += p }
            }
            require(out.size <= MAX_PORTS) { "At most $MAX_PORTS ports per test" }
        }
        require(out.isNotEmpty()) { "Enter at least one port" }
        return out.toList()
    }

    fun parsePortsOrEmpty(spec: String): List<Int> = try { if (spec.isBlank()) emptyList() else parsePorts(spec) } catch (_: Exception) { emptyList() }

    fun resolve(host: String): InetAddress = InetAddress.getByName(host.trim().removePrefix("[").removeSuffix("]"))

    fun tcp(host: String, addr: InetAddress, port: Int, timeoutMs: Int): ProbeResult {
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        return try {
            Socket().use { it.connect(InetSocketAddress(addr, port), timeoutMs) }
            ProbeResult("TCP", host, addr.hostAddress ?: "", port, PortState.OPEN, elapsed(), "TCP handshake completed", service(port, "TCP"))
        } catch (e: ConnectException) {
            val m = e.message.orEmpty()
            if (m.contains("refused", true)) ProbeResult("TCP", host, addr.hostAddress ?: "", port, PortState.CLOSED, elapsed(), "Connection refused (RST)", service(port, "TCP"))
            else ProbeResult("TCP", host, addr.hostAddress ?: "", port, PortState.FILTERED, null, m.ifBlank { "No response" }, service(port, "TCP"))
        } catch (e: SocketTimeoutException) {
            ProbeResult("TCP", host, addr.hostAddress ?: "", port, PortState.FILTERED, null, "No response within $timeoutMs ms (dropped by a firewall?)", service(port, "TCP"))
        } catch (e: NoRouteToHostException) {
            ProbeResult("TCP", host, addr.hostAddress ?: "", port, PortState.FILTERED, null, "Host unreachable / administratively prohibited", service(port, "TCP"))
        } catch (e: IOException) {
            ProbeResult("TCP", host, addr.hostAddress ?: "", port, PortState.UNKNOWN, null, e.message ?: e.javaClass.simpleName, service(port, "TCP"))
        }
    }

    /**
     * UDP probe: sends a protocol-appropriate datagram. A reply means OPEN; an ICMP port-unreachable means CLOSED;
     * silence is OPEN|FILTERED because many UDP services only answer valid requests and firewalls drop silently.
     */
    fun udp(host: String, addr: InetAddress, port: Int, timeoutMs: Int, retries: Int = 2): ProbeResult {
        val payload = udpPayload(port)
        var lastError: String? = null
        val start = System.nanoTime()
        repeat(retries + 1) { attempt ->
            try {
                DatagramSocket().use { s ->
                    s.soTimeout = timeoutMs
                    s.connect(addr, port)
                    s.send(DatagramPacket(payload, payload.size))
                    val buf = ByteArray(2048)
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    val ms = (System.nanoTime() - start) / 1_000_000
                    return ProbeResult("UDP", host, addr.hostAddress ?: "", port, PortState.OPEN, ms, "Received ${p.length}-byte reply", service(port, "UDP"))
                }
            } catch (e: PortUnreachableException) {
                return ProbeResult("UDP", host, addr.hostAddress ?: "", port, PortState.CLOSED, (System.nanoTime() - start) / 1_000_000,
                    "ICMP port unreachable", service(port, "UDP"))
            } catch (e: SocketTimeoutException) {
                lastError = null
            } catch (e: IOException) {
                lastError = e.message ?: e.javaClass.simpleName
                if (attempt == retries) return ProbeResult("UDP", host, addr.hostAddress ?: "", port, PortState.UNKNOWN, null, lastError!!, service(port, "UDP"))
            }
        }
        return ProbeResult("UDP", host, addr.hostAddress ?: "", port, PortState.OPEN_FILTERED, null,
            "No reply after ${retries + 1} probes — open (service silent) or filtered", service(port, "UDP"))
    }

    /** Payloads that elicit replies from common UDP services; otherwise an empty datagram. */
    fun udpPayload(port: Int): ByteArray = when (port) {
        53, 5353 -> dnsQuery()
        123 -> ByteArray(48).also { it[0] = 0x1B } // NTP v3 client request
        161 -> byteArrayOf( // SNMPv1 get-request sysDescr.0, community "public"
            0x30, 0x26, 0x02, 0x01, 0x00, 0x04, 0x06, 0x70, 0x75, 0x62, 0x6c, 0x69, 0x63, 0xa0.toByte(), 0x19, 0x02, 0x01, 0x01,
            0x02, 0x01, 0x00, 0x02, 0x01, 0x00, 0x30, 0x0e, 0x30, 0x0c, 0x06, 0x08, 0x2b, 0x06, 0x01, 0x02, 0x01, 0x01, 0x01, 0x00, 0x05, 0x00)
        137 -> byteArrayOf(0x13, 0x37, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0x20, 0x43, 0x4b) + ByteArray(30) { 0x41 } + byteArrayOf(0, 0, 0x21, 0, 1)
        1900 -> "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n".toByteArray()
        69 -> byteArrayOf(0, 1) + "probe.txt".toByteArray() + byteArrayOf(0) + "octet".toByteArray() + byteArrayOf(0)
        else -> "\r\n".toByteArray()
    }

    private fun dnsQuery(): ByteArray {
        val b = ByteBuffer.allocate(64)
        b.putShort(0x1234); b.putShort(0x0100); b.putShort(1); b.putShort(0); b.putShort(0); b.putShort(0)
        for (label in listOf("example", "com")) { b.put(label.length.toByte()); b.put(label.toByteArray()) }
        b.put(0); b.putShort(1); b.putShort(1)
        return b.array().copyOf(b.position())
    }
}
