package desk.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.pcap4j.core.BpfProgram.BpfCompileMode
import org.pcap4j.core.PcapNetworkInterface
import org.pcap4j.core.PcapNetworkInterface.PromiscuousMode
import org.pcap4j.core.Pcaps
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Listens for LLDP and Cisco Discovery Protocol frames on a chosen interface and extracts the neighbour information:
 * switch name, port, VLAN, management IP, platform. Needs Npcap installed on Windows (free from npcap.com).
 */
object Lldp {
    data class Neighbor(
        val localIface: String, val proto: String,
        val chassisId: String = "", val chassisType: String = "",
        val portId: String = "", val portDesc: String = "",
        val systemName: String = "", val systemDesc: String = "",
        val caps: String = "", val mgmtAddr: String = "", val vlanId: Int? = null,
        val firstSeenMs: Long = System.currentTimeMillis(), var lastSeenMs: Long = System.currentTimeMillis(),
    ) {
        val key: String get() = "$localIface|$proto|$chassisId|$portId"
    }

    class Capture(val iface: PcapNetworkInterface) {
        val neighbors = MutableStateFlow<List<Neighbor>>(emptyList())
        val error = MutableStateFlow<String?>(null)
        val running = MutableStateFlow(true)
        private val stop = AtomicBoolean(false)
        private var handle: org.pcap4j.core.PcapHandle? = null
        internal fun start() {
            Thread({
                try {
                    val h = iface.openLive(65536, PromiscuousMode.PROMISCUOUS, 1000)
                    handle = h
                    // LLDP = ethertype 0x88CC, CDP = LLC/SNAP with SNAP type 0x2000, STP = 0x4242
                    h.setFilter("ether proto 0x88cc or (ether dst 01:00:0c:cc:cc:cc) or (ether dst 01:80:c2:00:00:0e)", BpfCompileMode.OPTIMIZE)
                    while (!stop.get()) {
                        val pkt = try { h.nextPacketEx } catch (e: java.util.concurrent.TimeoutException) { continue } catch (_: Throwable) { break }
                        val raw = pkt.rawData
                        val n = parseFrame(iface.name, raw) ?: continue
                        neighbors.update { list ->
                            val existing = list.firstOrNull { it.key == n.key }
                            if (existing == null) list + n else list.map { if (it.key == n.key) it.copy(lastSeenMs = System.currentTimeMillis(), vlanId = n.vlanId ?: it.vlanId, mgmtAddr = n.mgmtAddr.ifBlank { it.mgmtAddr }) else it }
                        }
                    }
                } catch (e: Throwable) { error.value = e.message ?: e.javaClass.simpleName
                } finally { try { handle?.close() } catch (_: Throwable) {}; running.value = false }
            }, "lldp-capture").apply { isDaemon = true }.start()
        }
        fun stop() { stop.set(true) }
    }

    fun listInterfaces(): List<PcapNetworkInterface> = try { Pcaps.findAllDevs() ?: emptyList() } catch (_: Throwable) { emptyList() }

    /** Returns true when Npcap (or libpcap) is available at runtime. */
    fun available(): Boolean = try { Pcaps.findAllDevs(); true } catch (_: Throwable) { false }

    fun capture(iface: PcapNetworkInterface): Capture = Capture(iface).also { it.start() }

    // ---------- Parsers (small and strictly bounds-checked)

    private fun parseFrame(ifaceName: String, raw: ByteArray): Neighbor? {
        if (raw.size < 14) return null
        val etherType = ((raw[12].toInt() and 0xFF) shl 8) or (raw[13].toInt() and 0xFF)
        return when {
            etherType == 0x88CC -> parseLldp(ifaceName, raw, 14)
            // 802.3 length frame with LLC+SNAP (CDP)
            etherType <= 1500 && raw.size >= 22 && raw[14] == 0xAA.toByte() && raw[15] == 0xAA.toByte() && raw[16] == 0x03.toByte()
                && raw[17] == 0x00.toByte() && raw[18] == 0x00.toByte() && raw[19] == 0x0C.toByte()
                && raw[20] == 0x20.toByte() && raw[21] == 0x00.toByte() -> parseCdp(ifaceName, raw, 22)
            else -> null
        }
    }

    private fun parseLldp(iface: String, raw: ByteArray, off: Int): Neighbor {
        var i = off
        var chassisId = ""; var chassisType = ""; var portId = ""; var portDesc = ""
        var name = ""; var desc = ""; var caps = ""; var mgmt = ""; var vlan: Int? = null
        while (i + 2 <= raw.size) {
            val hdr = ((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF)
            val type = hdr ushr 9; val len = hdr and 0x1FF
            i += 2; if (i + len > raw.size) break
            when (type) {
                0 -> { i += len; break } // End
                1 -> { chassisType = chassisSubtype(raw[i].toInt() and 0xFF); chassisId = formatId(raw[i].toInt() and 0xFF, raw.copyOfRange(i + 1, i + len)) }
                2 -> { portId = formatId(raw[i].toInt() and 0xFF, raw.copyOfRange(i + 1, i + len)) }
                3 -> {} // TTL
                4 -> portDesc = String(raw, i, len, Charsets.UTF_8).trim()
                5 -> name = String(raw, i, len, Charsets.UTF_8).trim()
                6 -> desc = String(raw, i, len, Charsets.UTF_8).trim()
                7 -> caps = capBits(((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF))
                8 -> if (len >= 2 + 1 + 4 && raw[i + 1].toInt() == 1) {
                    mgmt = InetAddress.getByAddress(raw.copyOfRange(i + 2, i + 6)).hostAddress
                }
                127 -> { // organisationally specific TLVs — look for port VLAN (802.1 OUI 00:80:c2 subtype 1)
                    if (len >= 4 && raw[i] == 0x00.toByte() && raw[i + 1] == 0x80.toByte() && raw[i + 2] == 0xC2.toByte()) {
                        when (raw[i + 3].toInt() and 0xFF) {
                            1 -> if (len >= 6) vlan = ((raw[i + 4].toInt() and 0xFF) shl 8) or (raw[i + 5].toInt() and 0xFF)
                        }
                    }
                }
            }
            i += len
        }
        return Neighbor(iface, "LLDP", chassisId, chassisType, portId, portDesc, name, desc, caps, mgmt, vlan)
    }

    private fun chassisSubtype(s: Int) = when (s) { 1 -> "component"; 2 -> "ifAlias"; 3 -> "port"; 4 -> "MAC"; 5 -> "address"; 6 -> "ifName"; 7 -> "local"; else -> "subtype $s" }

    private fun formatId(subtype: Int, data: ByteArray): String = when {
        subtype == 4 && data.size == 6 -> data.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        subtype == 5 && data.size == 5 && data[0].toInt() == 1 -> InetAddress.getByAddress(data.copyOfRange(1, 5)).hostAddress
        data.all { (it.toInt() and 0xFF) in 0x20..0x7E } -> String(data, Charsets.UTF_8)
        else -> data.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
    }

    private fun capBits(b: Int): String {
        val names = listOf("Other", "Repeater", "Bridge", "AP", "Router", "Phone", "DOCSIS", "Station", "C-VLAN", "S-VLAN", "TPMR")
        return (0 until names.size).filter { b shr it and 1 == 1 }.joinToString(",") { names[it] }
    }

    private fun parseCdp(iface: String, raw: ByteArray, off: Int): Neighbor {
        var i = off + 4 // skip version, ttl, checksum
        var name = ""; var portId = ""; var platform = ""; var mgmt = ""; var vlan: Int? = null; var caps = ""
        while (i + 4 <= raw.size) {
            val type = ((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF)
            val len = ((raw[i + 2].toInt() and 0xFF) shl 8) or (raw[i + 3].toInt() and 0xFF)
            if (len < 4 || i + len > raw.size) break
            val data = raw.copyOfRange(i + 4, i + len)
            when (type) {
                0x0001 -> name = String(data, Charsets.UTF_8).trim()
                0x0002 -> if (data.size >= 9) {
                    val count = ((data[0].toInt() and 0xFF) shl 24) or ((data[1].toInt() and 0xFF) shl 16) or ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
                    if (count > 0 && data[8].toInt() == 0xCC) mgmt = InetAddress.getByAddress(data.copyOfRange(data.size - 4, data.size)).hostAddress
                }
                0x0003 -> portId = String(data, Charsets.UTF_8).trim()
                0x0004 -> caps = capBits(((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF))
                0x0006 -> platform = String(data, Charsets.UTF_8).trim()
                0x000A -> if (data.size >= 2) vlan = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
            }
            i += len
        }
        return Neighbor(iface, "CDP", "", "", portId, "", name, platform, caps, mgmt, vlan)
    }
}
