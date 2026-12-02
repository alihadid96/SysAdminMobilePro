package desk.net

import desk.ui.Toasts
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Send a Wake-on-LAN magic packet to [mac] on the local broadcast address. */
fun wakeOnLan(mac: String, broadcast: String = "255.255.255.255", port: Int = 9) {
    try {
        val bytes = mac.split(':', '-').map { it.toInt(16).toByte() }
        require(bytes.size == 6) { "Invalid MAC" }
        val packet = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { bytes[it % 6] }
        DatagramSocket().use { s ->
            s.broadcast = true
            s.send(DatagramPacket(packet, packet.size, InetAddress.getByName(broadcast), port))
        }
        Toasts.show("Wake-on-LAN sent to $mac")
    } catch (e: Exception) { Toasts.show("Wake-on-LAN failed: ${e.message}") }
}
