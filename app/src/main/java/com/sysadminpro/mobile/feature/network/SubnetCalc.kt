package com.sysadminpro.mobile.feature.network

import java.math.BigInteger
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

data class SubnetInfo(val rows: List<Pair<String, String>>)

/** IPv4/IPv6 subnet and CIDR calculators. Pure functions, no network access. */
object SubnetCalc {
    private fun parseAddr(s: String): InetAddress {
        val t = s.trim()
        require(t.matches(Regex("[0-9a-fA-F.:]+"))) { "Enter a numeric IPv4 or IPv6 address" }
        return InetAddress.getByName(t)
    }

    private fun v4(i: Long) = "${(i shr 24) and 255}.${(i shr 16) and 255}.${(i shr 8) and 255}.${i and 255}"

    private fun toLong(a: InetAddress): Long = a.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }

    fun calculate(input: String): SubnetInfo {
        val parts = input.trim().split('/')
        val addr = parseAddr(parts[0])
        return if (addr is Inet4Address) {
            val prefix = when {
                parts.size < 2 -> 32
                parts[1].contains('.') -> maskToPrefix(parts[1])
                else -> parts[1].trim().toInt()
            }
            require(prefix in 0..32) { "Prefix must be 0–32" }
            val ip = toLong(addr)
            val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
            val net = ip and mask
            val bc = net or (mask.inv() and 0xFFFFFFFFL)
            val total = 1L shl (32 - prefix)
            val hosts = when (prefix) { 32 -> 1L; 31 -> 2L; else -> total - 2 }
            val first = if (prefix >= 31) net else net + 1
            val last = if (prefix >= 31) bc else bc - 1
            val cls = when ((ip shr 24).toInt()) { in 0..127 -> "A"; in 128..191 -> "B"; in 192..223 -> "C"; in 224..239 -> "D (multicast)"; else -> "E" }
            val priv = addr.isSiteLocalAddress || (ip shr 22) == (0x64400000L shr 22) // RFC1918 / CGNAT 100.64/10
            SubnetInfo(listOf(
                "Address" to v4(ip), "Network" to "${v4(net)}/$prefix", "Netmask" to v4(mask),
                "Wildcard" to v4(mask.inv() and 0xFFFFFFFFL), "Broadcast" to v4(bc),
                "First host" to v4(first), "Last host" to v4(last), "Usable hosts" to "%,d".format(hosts),
                "Total addresses" to "%,d".format(total), "Class" to cls,
                "Type" to when { addr.isLoopbackAddress -> "Loopback"; priv -> "Private"; addr.isLinkLocalAddress -> "Link-local"; else -> "Public" },
                "Binary mask" to java.lang.Long.toBinaryString(mask).padStart(32, '0').chunked(8).joinToString("."),
                "Reverse zone" to v4(net).split('.').reversed().drop(((32 - prefix) / 8).coerceAtMost(3)).joinToString(".") + ".in-addr.arpa",
            ))
        } else {
            val prefix = if (parts.size < 2) 128 else parts[1].trim().toInt()
            require(prefix in 0..128) { "Prefix must be 0–128" }
            val ip = BigInteger(1, addr.address)
            val all = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
            val mask = all.shiftRight(prefix).xor(all)
            val net = ip.and(mask)
            val last = net.or(mask.xor(all))
            fun fmt(b: BigInteger): String {
                val bytes = b.toByteArray().let { if (it.size > 16) it.copyOfRange(it.size - 16, it.size) else ByteArray(16 - it.size) + it }
                return (InetAddress.getByAddress(bytes) as Inet6Address).hostAddress ?: ""
            }
            SubnetInfo(listOf(
                "Address" to fmt(ip), "Network" to "${fmt(net)}/$prefix", "First address" to fmt(net),
                "Last address" to fmt(last), "Total addresses" to "2^${128 - prefix}" + if (128 - prefix <= 64) " (${BigInteger.ONE.shiftLeft(128 - prefix)})" else "",
                "/64 subnets" to if (prefix <= 64) "2^${64 - prefix}" else "—",
                "Type" to when { addr.isLoopbackAddress -> "Loopback"; addr.isLinkLocalAddress -> "Link-local"; (addr.address[0].toInt() and 0xFE) == 0xFC -> "Unique local (ULA)"; else -> "Global" },
            ))
        }
    }

    fun maskToPrefix(mask: String): Int {
        val m = toLong(parseAddr(mask))
        val p = java.lang.Long.bitCount(m)
        require(m == ((0xFFFFFFFFL shl (32 - p)) and 0xFFFFFFFFL) || p == 0) { "Non-contiguous netmask" }
        return p
    }

    /** Converts an IPv4 range into the minimal list of CIDR blocks. */
    fun rangeToCidrs(startIp: String, endIp: String): List<String> {
        var start = toLong(parseAddr(startIp))
        val end = toLong(parseAddr(endIp))
        require(start <= end) { "Start must be ≤ end" }
        val out = mutableListOf<String>()
        while (start <= end) {
            var size = 32
            while (size > 0) {
                val mask = (0xFFFFFFFFL shl (33 - size)) and 0xFFFFFFFFL
                if (start and mask != start) break
                val bcast = start or (mask.inv() and 0xFFFFFFFFL)
                if (bcast > end) break
                size--
            }
            out += "${v4(start)}/$size"
            start += 1L shl (32 - size)
            if (out.size > 512) break
        }
        return out
    }
}
