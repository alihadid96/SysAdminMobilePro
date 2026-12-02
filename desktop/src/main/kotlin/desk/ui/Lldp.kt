package desk.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.util.Fmt
import desk.net.Lldp
import org.pcap4j.core.PcapNetworkInterface

@Composable
fun LldpScreen() {
    var available by remember { mutableStateOf(Lldp.available()) }
    var ifaces by remember { mutableStateOf<List<PcapNetworkInterface>>(Lldp.listInterfaces()) }
    var selected by remember { mutableStateOf<PcapNetworkInterface?>(ifaces.firstOrNull { !it.isLoopBack }) }
    var capture by remember { mutableStateOf<Lldp.Capture?>(null) }
    val neighbors = capture?.neighbors?.collectAsState()?.value ?: emptyList()
    val error = capture?.error?.collectAsState()?.value
    val running = capture?.running?.collectAsState()?.value ?: false

    DisposableEffect(Unit) { onDispose { capture?.stop() } }

    Page("LLDP / CDP neighbours", "Listens for Link Layer Discovery Protocol and Cisco Discovery Protocol frames to find the switch and port you are plugged into") {
        if (!available) {
            Panel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Default.Warning, null, tint = C.warn)
                    Column {
                        Text("Npcap is not installed", fontWeight = FontWeight.SemiBold)
                        Text("Capturing LLDP/CDP needs raw network access. Install Npcap (free) from npcap.com, then restart this app.", fontSize = 12.sp, color = C.muted)
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = {
                        runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI("https://npcap.com/#download")) }
                    }, modifier = Modifier.width(200.dp)) { Text("Download Npcap", maxLines = 1) }
                    OutlinedButton(onClick = { available = Lldp.available(); ifaces = Lldp.listInterfaces() }, modifier = Modifier.width(110.dp)) { Text("Recheck", maxLines = 1) }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("While you wait, you can also read neighbour information through SNMP in the SNMP toolkit → Neighbours tab — no Npcap needed if the switch has LLDP/CDP data exposed.",
                fontSize = 12.sp, color = C.muted)
            return@Page
        }

        Panel(Modifier.fillMaxWidth(), title = "Capture") {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Interface", fontSize = 12.sp, color = C.muted)
                    Picker("", ifaces, selected, { "${it.name}  ${it.description?.take(60) ?: ""}" }, { selected = it }, Modifier.fillMaxWidth())
                }
                if (running) OutlinedButton(onClick = { capture?.stop() }) { Text("Stop capture") }
                else Button(enabled = selected != null, onClick = {
                    capture?.stop()
                    capture = selected?.let { Lldp.capture(it) }
                }) { Text("Start capture") }
                OutlinedButton(enabled = capture != null, onClick = {
                    capture?.stop(); capture = selected?.let { Lldp.capture(it) }
                }) { Text("Clear") }
            }
            Text("LLDP sends every 30 seconds by default, so expect a short wait before the first neighbour appears.",
                fontSize = 11.sp, color = C.muted, modifier = Modifier.padding(top = 6.dp))
        }
        ErrorText(error)
        Spacer(Modifier.height(10.dp))
        Panel(Modifier.fillMaxSize(), title = "Neighbours heard (${neighbors.size})") {
            if (neighbors.isEmpty()) Empty(if (running) "Listening for LLDP and CDP frames…" else "Click “Start capture” to begin listening.")
            SelectionContainer {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(neighbors, key = { it.key }) { n ->
                        Panel(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Badge(n.proto, if (n.proto == "LLDP") C.info else Color(0xFFCA8A04))
                                Column(Modifier.weight(1f)) {
                                    Text(n.systemName.ifBlank { n.chassisId }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text("You are plugged into port: ${n.portId.ifBlank { n.portDesc }}" +
                                        (n.vlanId?.let { " (VLAN $it)" } ?: ""), fontSize = 12.sp, color = C.primary)
                                }
                                Text("last seen ${Fmt.ago(n.lastSeenMs)}", fontSize = 11.sp, color = C.muted)
                            }
                            Spacer(Modifier.height(6.dp))
                            KV(listOfNotNull(
                                "Local interface" to n.localIface,
                                if (n.systemDesc.isNotBlank()) "System description" to n.systemDesc else null,
                                if (n.chassisId.isNotBlank()) "Chassis" to "${n.chassisId}  (${n.chassisType})" else null,
                                if (n.portId.isNotBlank()) "Remote port id" to n.portId else null,
                                if (n.portDesc.isNotBlank()) "Remote port description" to n.portDesc else null,
                                if (n.caps.isNotBlank()) "Capabilities" to n.caps else null,
                                if (n.mgmtAddr.isNotBlank()) "Management address" to n.mgmtAddr else null,
                                n.vlanId?.let { "Port VLAN" to it.toString() },
                            ), 170, mono = true)
                        }
                    }
                }
            }
        }
    }
}
