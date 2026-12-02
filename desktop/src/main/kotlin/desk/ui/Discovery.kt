@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package desk.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import desk.net.Discovery
import desk.net.Host
import desk.net.OuiDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.NetworkInterface

@Composable
fun DiscoveryScreen() {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("ARP sweep") }
    Page("Network discovery", "Find devices, DHCP servers and advertised services on your network") {
        TabRow(selectedTabIndex = listOf("ARP sweep", "DHCP servers", "mDNS / Bonjour").indexOf(tab)) {
            listOf("ARP sweep", "DHCP servers", "mDNS / Bonjour").forEach { Tab(it == tab, { tab = it }, text = { Text(it) }) }
        }
        Spacer(Modifier.height(10.dp))
        when (tab) {
            "ARP sweep" -> ArpSweepTool(scope)
            "DHCP servers" -> DhcpTool(scope)
            else -> MdnsTool(scope)
        }
    }
}

// ---------- ARP sweep

@Composable
private fun ArpSweepTool(scope: kotlinx.coroutines.CoroutineScope) {
    val ifaces = remember { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && it.hardwareAddress != null } }
    var iface by remember { mutableStateOf(ifaces.firstOrNull()) }
    var running by remember { mutableStateOf(false) }
    var hosts by remember { mutableStateOf<List<Host>>(emptyList()) }
    var progress by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text("Interface", fontSize = 12.sp, color = C.muted)
            Picker("", ifaces, iface, {
                val v4 = it.interfaceAddresses.firstOrNull { ia -> ia.address is java.net.Inet4Address }
                "${it.displayName}  (${v4?.address?.hostAddress ?: "—"}/${v4?.networkPrefixLength ?: 0})"
            }, { iface = it }, Modifier.fillMaxWidth())
        }
        if (running) OutlinedButton(onClick = { job?.cancel(); running = false }) { Text("Stop") }
        else Button(enabled = iface != null, onClick = {
            val nic = iface ?: return@Button
            hosts = emptyList(); progress = "Pinging subnet…"; running = true
            job = scope.launch {
                try {
                    val live = mutableListOf<Host>()
                    withContext(Dispatchers.IO) {
                        Discovery.arpSweep(nic, onFound = { h ->
                            val existing = live.indexOfFirst { it.ip == h.ip }
                            val merged = if (existing >= 0) live[existing].copy(
                                mac = h.mac ?: live[existing].mac,
                                vendor = h.vendor ?: live[existing].vendor,
                                latencyMs = h.latencyMs ?: live[existing].latencyMs,
                                source = if (h.mac != null) "arp" else live[existing].source,
                            ) else h
                            if (existing >= 0) live[existing] = merged else live += merged
                            hosts = live.sortedBy { ipKey(it.ip) }
                            progress = "${live.size} host(s) so far"
                        })
                    }
                    progress = "Scan complete — ${hosts.size} host(s)"
                } catch (e: Exception) { progress = "Error: ${e.message}" }
                running = false
            }
        }) { Text("Scan network") }
    }
    Text(progress, fontSize = 12.sp, color = C.muted, modifier = Modifier.padding(top = 6.dp))
    Spacer(Modifier.height(10.dp))
    if (running) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    Panel(Modifier.fillMaxSize(), title = "Hosts (${hosts.size})", trailing = {
        OutlinedButton(enabled = hosts.isNotEmpty(), onClick = {
            val f = chooseFile("Export CSV", save = true, defaultName = "hosts.csv").firstOrNull() ?: return@OutlinedButton
            f.writeText("ip,mac,vendor,hostname,latency_ms,source\n" + hosts.joinToString("\n") {
                "${it.ip},${it.mac ?: ""},${it.vendor ?: ""},${it.hostname ?: ""},${it.latencyMs ?: ""},${it.source}"
            })
            Toasts.show("Saved ${hosts.size} host(s) to ${f.absolutePath}")
        }) { Text("Export CSV") }
    }) {
        HostTable(hosts)
    }
}

private fun ipKey(ip: String): Long {
    val p = ip.split('.').mapNotNull { it.toIntOrNull() }
    if (p.size != 4) return 0L
    return (p[0].toLong() shl 24) or (p[1].toLong() shl 16) or (p[2].toLong() shl 8) or p[3].toLong()
}

@Composable
private fun HostTable(hosts: List<Host>) {
    val cols = listOf("IP" to 140, "MAC" to 160, "Vendor" to 180, "Hostname" to 220, "RTT" to 80, "Source" to 70)
    val hscroll = rememberScrollState()
    Row(Modifier.horizontalScroll(hscroll)) { cols.forEach { (h, w) -> Text(h, Modifier.width(w.dp), fontWeight = FontWeight.SemiBold, fontSize = 12.sp) } }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().horizontalScroll(hscroll)) {
            items(hosts, key = { it.ip }) { h ->
                ContextMenuArea(items = {
                    listOfNotNull(
                        ContextMenuItem("Copy IP") { copyText(h.ip) },
                        h.mac?.let { ContextMenuItem("Copy MAC") { copyText(it) } },
                        ContextMenuItem("Ping") { Nav.networkTool.value = "Ping"; Nav.go(Screen.NETWORK); Toasts.show("Opened Network tools — paste ${h.ip}") },
                        h.mac?.let { ContextMenuItem("Wake on LAN") { desk.net.wakeOnLan(it) } },
                    )
                }) {
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(h.ip, Modifier.width(140.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(h.mac ?: "—", Modifier.width(160.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(h.vendor ?: (h.mac?.let { OuiDb.lookup(it) } ?: "—"), Modifier.width(180.dp), fontSize = 12.sp, maxLines = 1)
                        Text(h.hostname ?: "—", Modifier.width(220.dp), fontSize = 12.sp, maxLines = 1)
                        Text(h.latencyMs?.let { "$it ms" } ?: "—", Modifier.width(80.dp), fontSize = 12.sp)
                        Text(h.source, Modifier.width(70.dp), fontSize = 12.sp, color = C.muted)
                    }
                }
            }
        }
    }
}

// ---------- DHCP

@Composable
private fun DhcpTool(scope: kotlinx.coroutines.CoroutineScope) {
    var running by remember { mutableStateOf(false) }
    var servers by remember { mutableStateOf<List<Discovery.DhcpServer>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        Text("Sends DHCPDISCOVER on every interface and listens for OFFERs.", fontSize = 12.sp, color = C.muted, modifier = Modifier.weight(1f).padding(top = 4.dp))
        Button(enabled = !running, onClick = {
            running = true; servers = emptyList(); error = null
            scope.launch {
                try { servers = Discovery.discoverDhcp() } catch (e: Exception) { error = e.message }
                running = false
            }
        }) { Text(if (running) "Discovering…" else "Discover") }
    }
    Text("Note: Windows may already hold UDP port 68. If this returns nothing, temporarily stop the \"DHCP Client\" service.", fontSize = 11.sp, color = C.warn, modifier = Modifier.padding(top = 6.dp))
    ErrorText(error)
    Spacer(Modifier.height(10.dp))
    Panel(Modifier.fillMaxSize(), title = "DHCP servers (${servers.size})") {
        if (servers.isEmpty() && !running) Empty("No DHCP servers answered yet.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(servers, key = { it.ip }) { s ->
                Surface(shape = RoundedCornerShape(4.dp), color = C.panel, border = androidx.compose.foundation.BorderStroke(1.dp, C.border), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Dns, null, Modifier.size(16.dp), tint = C.primary); Spacer(Modifier.width(6.dp))
                            Text(s.ip, fontWeight = FontWeight.SemiBold)
                            s.leaseSec?.let { Spacer(Modifier.width(10.dp)); Badge("lease ${it / 60} min", C.info) }
                        }
                        KV(listOfNotNull(
                            "Offered IP" to (s.offered ?: "—"),
                            s.router?.let { "Default gateway" to it },
                            if (s.dns.isNotEmpty()) "DNS servers" to s.dns.joinToString(", ") else null,
                        ), 140, true)
                    }
                }
            }
        }
    }
}

// ---------- mDNS

@Composable
private fun MdnsTool(scope: kotlinx.coroutines.CoroutineScope) {
    var running by remember { mutableStateOf(false) }
    var records by remember { mutableStateOf<List<Discovery.MdnsRecord>>(emptyList()) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        Text("Looks for Chromecast, AirPlay, printers, NAS, SSH servers and other mDNS/Bonjour services.", fontSize = 12.sp, color = C.muted, modifier = Modifier.weight(1f).padding(top = 4.dp))
        Button(enabled = !running, onClick = {
            running = true; records = emptyList()
            scope.launch {
                try { records = Discovery.mdnsDiscover() } catch (_: Exception) {}
                running = false
            }
        }) { Text(if (running) "Listening…" else "Discover") }
    }
    Spacer(Modifier.height(10.dp))
    val grouped = records.groupBy { it.service }.toSortedMap()
    Panel(Modifier.fillMaxSize(), title = "Advertised services (${records.size} records, ${grouped.size} services)") {
        if (records.isEmpty() && !running) Empty("No services discovered yet.")
        LazyColumn(Modifier.fillMaxSize()) {
            grouped.forEach { (svc, list) ->
                item { Text(svc, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = C.primary, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)) }
                items(list, key = { it.service + "|" + it.name + "|" + (it.ip ?: "") + "|" + (it.port ?: 0) }) { r ->
                    Row(Modifier.padding(start = 10.dp, bottom = 2.dp)) {
                        Text(r.name, Modifier.weight(1f), fontSize = 12.sp, maxLines = 1)
                        if (r.ip != null) Text(r.ip, Modifier.width(140.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        if (r.port != null) Text(":${r.port}", Modifier.width(60.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(r.info, Modifier.width(260.dp), fontSize = 11.sp, color = C.muted, maxLines = 1)
                    }
                }
            }
        }
    }
}
