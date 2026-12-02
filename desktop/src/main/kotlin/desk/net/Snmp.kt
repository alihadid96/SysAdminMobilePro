package desk.net

import org.snmp4j.CommunityTarget
import org.snmp4j.PDU
import org.snmp4j.ScopedPDU
import org.snmp4j.Snmp
import org.snmp4j.Target
import org.snmp4j.UserTarget
import org.snmp4j.event.ResponseEvent
import org.snmp4j.mp.MPv3
import org.snmp4j.mp.SnmpConstants
import org.snmp4j.security.AuthMD5
import org.snmp4j.security.AuthSHA
import org.snmp4j.security.PrivAES128
import org.snmp4j.security.PrivDES
import org.snmp4j.security.SecurityLevel
import org.snmp4j.security.SecurityModels
import org.snmp4j.security.SecurityProtocols
import org.snmp4j.security.USM
import org.snmp4j.security.UsmUser
import org.snmp4j.smi.*
import org.snmp4j.transport.DefaultUdpTransportMapping
import java.net.InetAddress

/** How to talk to a switch or router via SNMP. */
data class SnmpTarget(
    val host: String, val port: Int = 161, val timeoutMs: Long = 2500, val retries: Int = 1,
    val version: Int = SnmpConstants.version2c, val community: String = "public",
    // v3 only
    val user: String = "", val authProto: String = "SHA", val authPass: String = "",
    val privProto: String = "AES", val privPass: String = "",
) {
    val label: String get() = "$host${if (version == SnmpConstants.version3) " v3/$user" else " v${if (version == SnmpConstants.version1) 1 else 2}c/${community.take(4)}***"}"
}

/** A row from an SNMP table walk. */
data class SnmpRow(val oid: String, val type: String, val value: String)

object SnmpClient {
    // Common OIDs we use across tools.
    const val SYS_DESCR = "1.3.6.1.2.1.1.1.0"
    const val SYS_OBJECT_ID = "1.3.6.1.2.1.1.2.0"
    const val SYS_UPTIME = "1.3.6.1.2.1.1.3.0"
    const val SYS_CONTACT = "1.3.6.1.2.1.1.4.0"
    const val SYS_NAME = "1.3.6.1.2.1.1.5.0"
    const val SYS_LOCATION = "1.3.6.1.2.1.1.6.0"
    // IF-MIB
    const val IF_NUMBER = "1.3.6.1.2.1.2.1.0"
    const val IF_DESCR = "1.3.6.1.2.1.2.2.1.2"
    const val IF_TYPE = "1.3.6.1.2.1.2.2.1.3"
    const val IF_MTU = "1.3.6.1.2.1.2.2.1.4"
    const val IF_SPEED = "1.3.6.1.2.1.2.2.1.5"
    const val IF_PHYS_ADDRESS = "1.3.6.1.2.1.2.2.1.6"
    const val IF_ADMIN_STATUS = "1.3.6.1.2.1.2.2.1.7"
    const val IF_OPER_STATUS = "1.3.6.1.2.1.2.2.1.8"
    const val IF_IN_OCTETS = "1.3.6.1.2.1.2.2.1.10"
    const val IF_IN_ERRORS = "1.3.6.1.2.1.2.2.1.14"
    const val IF_OUT_OCTETS = "1.3.6.1.2.1.2.2.1.16"
    const val IF_OUT_ERRORS = "1.3.6.1.2.1.2.2.1.20"
    // ifXTable (high-speed)
    const val IF_NAME = "1.3.6.1.2.1.31.1.1.1.1"
    const val IF_ALIAS = "1.3.6.1.2.1.31.1.1.1.18"
    const val IF_HIGH_SPEED = "1.3.6.1.2.1.31.1.1.1.15"
    // Q-BRIDGE MIB — VLAN
    const val DOT1Q_VLAN_STATIC_NAME = "1.3.6.1.2.1.17.7.1.4.3.1.1"
    const val DOT1Q_VLAN_STATIC_EGRESS = "1.3.6.1.2.1.17.7.1.4.3.1.2"
    const val DOT1Q_VLAN_STATIC_UNTAGGED = "1.3.6.1.2.1.17.7.1.4.3.1.4"
    const val DOT1Q_VLAN_CURRENT_EGRESS = "1.3.6.1.2.1.17.7.1.4.2.1.4"
    const val DOT1Q_VLAN_CURRENT_UNTAGGED = "1.3.6.1.2.1.17.7.1.4.2.1.5"
    const val DOT1Q_PVID = "1.3.6.1.2.1.17.7.1.4.5.1.1"
    // BRIDGE-MIB — MAC address table
    const val DOT1D_TP_FDB_ADDRESS = "1.3.6.1.2.1.17.4.3.1.1"
    const val DOT1D_TP_FDB_PORT = "1.3.6.1.2.1.17.4.3.1.2"
    const val DOT1D_BASE_PORT_IF_INDEX = "1.3.6.1.2.1.17.1.4.1.2"
    // Q-BRIDGE MAC table (preferred on managed switches)
    const val DOT1Q_TP_FDB_PORT = "1.3.6.1.2.1.17.7.1.2.2.1.2"
    // LLDP-MIB — neighbour table
    const val LLDP_REM_CHASSIS_ID = "1.0.8802.1.1.2.1.4.1.1.5"
    const val LLDP_REM_PORT_ID = "1.0.8802.1.1.2.1.4.1.1.7"
    const val LLDP_REM_PORT_DESC = "1.0.8802.1.1.2.1.4.1.1.8"
    const val LLDP_REM_SYS_NAME = "1.0.8802.1.1.2.1.4.1.1.9"
    const val LLDP_REM_SYS_DESC = "1.0.8802.1.1.2.1.4.1.1.10"
    // CDP (Cisco)
    const val CDP_CACHE_DEVICE_ID = "1.3.6.1.4.1.9.9.23.1.2.1.1.6"
    const val CDP_CACHE_DEVICE_PORT = "1.3.6.1.4.1.9.9.23.1.2.1.1.7"
    const val CDP_CACHE_PLATFORM = "1.3.6.1.4.1.9.9.23.1.2.1.1.8"
    const val CDP_CACHE_ADDRESS = "1.3.6.1.4.1.9.9.23.1.2.1.1.4"

    // Known enterprise OIDs → vendor name.
    private val vendors = mapOf(
        "1.3.6.1.4.1.9" to "Cisco", "1.3.6.1.4.1.2011" to "Huawei", "1.3.6.1.4.1.14823" to "Aruba",
        "1.3.6.1.4.1.4526" to "NETGEAR", "1.3.6.1.4.1.11" to "HP/HPE", "1.3.6.1.4.1.171" to "D-Link",
        "1.3.6.1.4.1.890" to "Zyxel", "1.3.6.1.4.1.6027" to "Dell", "1.3.6.1.4.1.1991" to "Brocade",
        "1.3.6.1.4.1.2636" to "Juniper", "1.3.6.1.4.1.12356" to "Fortinet", "1.3.6.1.4.1.25461" to "Palo Alto",
        "1.3.6.1.4.1.8072" to "Linux (Net-SNMP)", "1.3.6.1.4.1.311" to "Microsoft Windows",
        "1.3.6.1.4.1.4874" to "Ericsson", "1.3.6.1.4.1.52" to "Enterasys", "1.3.6.1.4.1.3375" to "F5",
    )
    fun vendorFor(sysObjectId: String): String =
        vendors.entries.firstOrNull { sysObjectId.startsWith(it.key + ".") || sysObjectId == it.key }?.value ?: "Unknown vendor"

    private fun targetFor(t: SnmpTarget): Target<UdpAddress> {
        val addr = UdpAddress(InetAddress.getByName(t.host), t.port)
        return if (t.version == SnmpConstants.version3) {
            UserTarget<UdpAddress>().apply {
                address = addr; timeout = t.timeoutMs; retries = t.retries; version = t.version
                securityName = OctetString(t.user); securityLevel = when {
                    t.authPass.isBlank() -> SecurityLevel.NOAUTH_NOPRIV
                    t.privPass.isBlank() -> SecurityLevel.AUTH_NOPRIV
                    else -> SecurityLevel.AUTH_PRIV
                }
            }
        } else CommunityTarget<UdpAddress>().apply {
            address = addr; timeout = t.timeoutMs; retries = t.retries; version = t.version
            community = OctetString(t.community)
        }
    }

    private inline fun <R> withSession(t: SnmpTarget, block: (Snmp) -> R): R {
        val tr = DefaultUdpTransportMapping().apply { listen() }
        val sn = Snmp(tr)
        try {
            if (t.version == SnmpConstants.version3) {
                val usm = USM(SecurityProtocols.getInstance().addDefaultProtocols(), OctetString(MPv3.createLocalEngineID()), 0)
                SecurityModels.getInstance().addSecurityModel(usm)
                val authOid = if (t.authProto.equals("MD5", true)) AuthMD5.ID else AuthSHA.ID
                val privOid = if (t.privProto.equals("DES", true)) PrivDES.ID else PrivAES128.ID
                usm.addUser(OctetString(t.user), UsmUser(OctetString(t.user),
                    if (t.authPass.isNotBlank()) authOid else null,
                    if (t.authPass.isNotBlank()) OctetString(t.authPass) else null,
                    if (t.privPass.isNotBlank()) privOid else null,
                    if (t.privPass.isNotBlank()) OctetString(t.privPass) else null))
            }
            return block(sn)
        } finally { try { sn.close() } catch (_: Exception) {} }
    }

    private fun newPdu(t: SnmpTarget, type: Int = PDU.GET): PDU = if (t.version == SnmpConstants.version3) ScopedPDU() else PDU().also { it.type = type }

    fun get(t: SnmpTarget, vararg oids: String): Map<String, String> = withSession(t) { snmp ->
        val pdu = newPdu(t, PDU.GET); oids.forEach { pdu.add(VariableBinding(OID(it))) }
        val r: ResponseEvent<UdpAddress> = snmp.send(pdu, targetFor(t)) ?: throw SnmpException("Request failed")
        val resp = r.response ?: throw SnmpException("Timeout from ${t.host}")
        if (resp.errorStatus != 0) throw SnmpException("SNMP error: ${resp.errorStatusText}")
        resp.variableBindings.associate { it.oid.toString() to formatVar(it.variable) }
    }

    fun walk(t: SnmpTarget, baseOid: String, limit: Int = 10_000): List<SnmpRow> = withSession(t) { snmp ->
        val base = OID(baseOid); var cur = OID(base)
        val out = mutableListOf<SnmpRow>()
        while (out.size < limit) {
            val pdu = newPdu(t, PDU.GETNEXT); pdu.add(VariableBinding(cur))
            val ev = snmp.send(pdu, targetFor(t)) ?: throw SnmpException("Request failed")
            val resp = ev.response ?: throw SnmpException("Timeout from ${t.host} (walked ${out.size} rows)")
            if (resp.errorStatus != 0) throw SnmpException("SNMP error: ${resp.errorStatusText}")
            val vb = resp.variableBindings.firstOrNull() ?: break
            val next = vb.oid
            if (!next.startsWith(base) || vb.isException) break
            out += SnmpRow(next.toString(), org.snmp4j.smi.AbstractVariable.getSyntaxString(vb.variable.syntax), formatVar(vb.variable))
            cur = next
        }
        out
    }

    /** Groups a walk's rows by index (OID suffix after baseOid). */
    fun walkTable(t: SnmpTarget, columns: Map<String, String>): List<Map<String, String>> {
        val byIndex = HashMap<String, MutableMap<String, String>>()
        for ((colName, oid) in columns) {
            walk(t, oid).forEach { r ->
                val idx = r.oid.removePrefix("$oid.").removePrefix(".")
                byIndex.getOrPut(idx) { LinkedHashMap() }["_index"] = idx
                byIndex[idx]!![colName] = r.value
            }
        }
        return byIndex.values.sortedBy { it["_index"] ?: "" }.toList()
    }

    private fun formatVar(v: Variable): String = when (v) {
        is OctetString -> {
            // Many switches return raw MAC in OctetString. Detect printable vs bytes.
            if (v.length() in 1..255 && v.value.all { b -> b.toInt() in 0x09..0x0D || b.toInt() in 0x20..0x7E }) v.toString()
            else v.value.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        }
        is TimeTicks -> {
            val sec = v.value / 100
            val d = sec / 86400; val h = (sec % 86400) / 3600; val m = (sec % 3600) / 60; val s = sec % 60
            if (d > 0) "${d}d ${h}h ${m}m" else if (h > 0) "${h}h ${m}m ${s}s" else "${m}m ${s}s"
        }
        else -> v.toString()
    }
}

class SnmpException(msg: String) : Exception(msg)

/** Parse a Q-BRIDGE bitmap (OctetString of bytes, each bit = a port) into a list of 1-based port numbers. */
fun parsePortBitmap(hex: String): List<Int> {
    val bytes = hex.split(":").mapNotNull { runCatching { it.toInt(16).toByte() }.getOrNull() }
    val out = mutableListOf<Int>()
    for ((byteIdx, b) in bytes.withIndex()) for (bit in 0..7) if ((b.toInt() shr (7 - bit)) and 1 == 1) out += byteIdx * 8 + bit + 1
    return out
}

/** Convert MAC OctetString value (colon-separated hex) back to canonical form, or null if invalid. */
fun formatMac(s: String): String? {
    val parts = s.split(":").map { it.trim() }
    if (parts.size != 6 || parts.any { it.length != 2 || !it.all { c -> c.isDigit() || c.uppercaseChar() in 'A'..'F' } }) return null
    return parts.joinToString(":") { it.uppercase() }
}
