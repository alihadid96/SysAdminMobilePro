@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package desk.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import desk.net.SnmpClient
import desk.net.SnmpRow
import desk.net.SnmpTarget
import desk.net.formatMac
import desk.net.parsePortBitmap
import desk.net.OuiDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.snmp4j.mp.SnmpConstants

@Composable
fun SnmpScreen() {
    val scope = rememberCoroutineScope()
    // Target
    var host by remember { mutableStateOf("") }
    var community by remember { mutableStateOf("public") }
    var version by remember { mutableStateOf("v2c") }
    var port by remember { mutableStateOf(161) }
    // v3 only
    var user by remember { mutableStateOf("") }
    var authPass by remember { mutableStateOf("") }
    var privPass by remember { mutableStateOf("") }
    var authProto by remember { mutableStateOf("SHA") }
    var privProto by remember { mutableStateOf("AES") }

    fun target() = SnmpTarget(
        host = host.trim(), port = port,
        version = when (version) { "v1" -> SnmpConstants.version1; "v3" -> SnmpConstants.version3; else -> SnmpConstants.version2c },
        community = community, user = user, authPass = authPass, privPass = privPass, authProto = authProto, privProto = privProto,
    )

    var tab by remember { mutableStateOf("System") }
    val tabs = listOf("System", "Interfaces", "VLANs", "MAC address table", "Neighbours (LLDP/CDP)", "OID browser")

    Page("SNMP toolkit", "Query switches and routers over SNMP (Cisco, Huawei, Aruba, NETGEAR, …)") {
        Panel(Modifier.fillMaxWidth(), title = "Target") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                Field(host, { host = it }, "Host or IP *", Modifier.weight(2f))
                IntField(port, { port = it }, "Port", Modifier.width(80.dp))
                Column {
                    Text("Version", fontSize = 12.sp, color = C.muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("v1", "v2c", "v3").forEach { v -> FilterChip(v == version, { version = v }, label = { Text(v) }) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (version == "v3") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(user, { user = it }, "User name", Modifier.weight(1f))
                    Field(authPass, { authPass = it }, "Auth password", Modifier.weight(1f), password = true)
                    Field(privPass, { privPass = it }, "Privacy password", Modifier.weight(1f), password = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Text("Auth:", fontSize = 12.sp, color = C.muted, modifier = Modifier.padding(top = 4.dp))
                    Choice(listOf("MD5", "SHA"), authProto, { authProto = it })
                    Spacer(Modifier.width(10.dp))
                    Text("Privacy:", fontSize = 12.sp, color = C.muted, modifier = Modifier.padding(top = 4.dp))
                    Choice(listOf("DES", "AES"), privProto, { privProto = it })
                }
            } else {
                Field(community, { community = it }, "Community string (default: public)", password = true)
            }
        }
        Spacer(Modifier.height(10.dp))
        ScrollableTabRow(selectedTabIndex = tabs.indexOf(tab)) { tabs.forEach { Tab(it == tab, { tab = it }, text = { Text(it) }) } }
        Spacer(Modifier.height(8.dp))
        key(tab) {
            when (tab) {
                "System" -> SnmpSystemPane(::target, scope)
                "Interfaces" -> SnmpInterfacePane(::target, scope)
                "VLANs" -> SnmpVlanPane(::target, scope)
                "MAC address table" -> SnmpMacPane(::target, scope)
                "Neighbours (LLDP/CDP)" -> SnmpNeighbourPane(::target, scope)
                else -> SnmpOidPane(::target, scope)
            }
        }
    }
}

@Composable
private fun SnmpActionBar(running: Boolean, onRun: () -> Unit, onStop: (() -> Unit)? = null, label: String = "Query", extras: @Composable RowScope.() -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        extras()
        if (running && onStop != null) OutlinedButton(onClick = onStop) { Text("Stop") }
        else Button(enabled = !running, onClick = onRun) { Text(if (running) "Running…" else label) }
    }
}

// ---------- System

@Composable
private fun SnmpSystemPane(target: () -> SnmpTarget, scope: kotlinx.coroutines.CoroutineScope) {
    var running by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    SnmpActionBar(running, onRun = {
        running = true; error = null
        scope.launch(Dispatchers.IO) {
            try {
                val t = target()
                val vals = SnmpClient.get(t, SnmpClient.SYS_DESCR, SnmpClient.SYS_OBJECT_ID, SnmpClient.SYS_UPTIME,
                    SnmpClient.SYS_NAME, SnmpClient.SYS_CONTACT, SnmpClient.SYS_LOCATION, SnmpClient.IF_NUMBER)
                rows = listOf(
                    "Name" to (vals[SnmpClient.SYS_NAME] ?: "—"),
                    "Vendor" to SnmpClient.vendorFor(vals[SnmpClient.SYS_OBJECT_ID] ?: ""),
                    "Description" to (vals[SnmpClient.SYS_DESCR] ?: "—"),
                    "sysObjectID" to (vals[SnmpClient.SYS_OBJECT_ID] ?: "—"),
                    "Uptime" to (vals[SnmpClient.SYS_UPTIME] ?: "—"),
                    "Location" to (vals[SnmpClient.SYS_LOCATION] ?: "—"),
                    "Contact" to (vals[SnmpClient.SYS_CONTACT] ?: "—"),
                    "Interfaces" to (vals[SnmpClient.IF_NUMBER] ?: "—"),
                )
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            running = false
        }
    })
    ErrorText(error)
    Spacer(Modifier.height(10.dp))
    Panel(Modifier.fillMaxWidth()) { KV(rows, 140) }
}

// ---------- Interfaces

@Composable
private fun SnmpInterfacePane(target: () -> SnmpTarget, scope: kotlinx.coroutines.CoroutineScope) {
    var running by remember { mutableStateOf(false) }
    var ifs by remember { mutableStateOf<List<Map<String, String>>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    SnmpActionBar(running, onRun = {
        running = true; error = null
        scope.launch(Dispatchers.IO) {
            try {
                ifs = SnmpClient.walkTable(target(), mapOf(
                    "name" to SnmpClient.IF_DESCR,
                    "alias" to SnmpClient.IF_ALIAS,
                    "ifName" to SnmpClient.IF_NAME,
                    "type" to SnmpClient.IF_TYPE,
                    "speed" to SnmpClient.IF_SPEED,
                    "highspeed" to SnmpClient.IF_HIGH_SPEED,
                    "mac" to SnmpClient.IF_PHYS_ADDRESS,
                    "admin" to SnmpClient.IF_ADMIN_STATUS,
                    "oper" to SnmpClient.IF_OPER_STATUS,
                    "inOct" to SnmpClient.IF_IN_OCTETS,
                    "outOct" to SnmpClient.IF_OUT_OCTETS,
                    "inErr" to SnmpClient.IF_IN_ERRORS,
                    "outErr" to SnmpClient.IF_OUT_ERRORS,
                ))
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            running = false
        }
    }, label = "Walk ifTable")
    ErrorText(error)
    Spacer(Modifier.height(10.dp))
    Panel(Modifier.fillMaxSize(), title = "Interfaces (${ifs.size})", trailing = {
        OutlinedButton(enabled = ifs.isNotEmpty(), onClick = {
            val f = chooseFile("Export CSV", save = true, defaultName = "interfaces.csv").firstOrNull() ?: return@OutlinedButton
            f.writeText("index,name,alias,status,speed,mac,in_oct,out_oct,in_err,out_err\n" + ifs.joinToString("\n") {
                "${it["_index"]},${it["name"]},${it["alias"] ?: ""},${it["oper"] ?: ""}/${it["admin"] ?: ""},${hz(it["highspeed"], it["speed"])},${it["mac"] ?: ""},${it["inOct"] ?: ""},${it["outOct"] ?: ""},${it["inErr"] ?: ""},${it["outErr"] ?: ""}"
            })
            Toasts.show("Saved ${ifs.size} interfaces to ${f.absolutePath}")
        }) { Text("Export CSV") }
    }) {
        val cols = listOf("#" to 40, "Name" to 170, "Alias / description" to 240, "Status" to 90, "Speed" to 90, "In bytes" to 110, "Out bytes" to 110, "Errors" to 80)
        Row { cols.forEach { (h, w) -> Text(h, Modifier.width(w.dp), fontWeight = FontWeight.SemiBold, fontSize = 12.sp) } }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize()) {
                items(ifs, key = { it["_index"] ?: it.hashCode().toString() }) { r ->
                    val up = r["oper"]?.contains("up", true) == true
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(r["_index"] ?: "", Modifier.width(40.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(r["name"] ?: r["ifName"] ?: "—", Modifier.width(170.dp), fontSize = 12.sp, maxLines = 1)
                        Text(r["alias"] ?: "", Modifier.width(240.dp), fontSize = 12.sp, maxLines = 1, color = C.muted)
                        Box(Modifier.width(90.dp)) { Badge(r["oper"]?.lowercase() ?: "—", if (up) C.ok else C.bad) }
                        Text(hz(r["highspeed"], r["speed"]), Modifier.width(90.dp), fontSize = 12.sp)
                        Text(prettyBytes(r["inOct"]), Modifier.width(110.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(prettyBytes(r["outOct"]), Modifier.width(110.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        val errs = (r["inErr"]?.toLongOrNull() ?: 0) + (r["outErr"]?.toLongOrNull() ?: 0)
                        Text(if (errs == 0L) "0" else errs.toString(), Modifier.width(80.dp), fontSize = 12.sp, color = if (errs > 0) C.bad else C.muted)
                    }
                }
            }
        }
    }
}

private fun hz(high: String?, base: String?): String {
    val h = high?.toLongOrNull()
    val b = base?.toLongOrNull()
    val bps = if (h != null && h > 0) h * 1_000_000L else b ?: 0L
    return when {
        bps == 0L -> "—"
        bps >= 1_000_000_000L -> "${bps / 1_000_000_000} Gbps"
        bps >= 1_000_000L -> "${bps / 1_000_000} Mbps"
        else -> "${bps / 1_000} kbps"
    }
}

private fun prettyBytes(v: String?): String {
    val n = v?.toLongOrNull() ?: return "—"
    return when {
        n >= 1_000_000_000L -> "%.1f GB".format(n / 1e9)
        n >= 1_000_000L -> "%.1f MB".format(n / 1e6)
        n >= 1_000L -> "%.1f kB".format(n / 1e3)
        else -> "$n B"
    }
}

// ---------- VLANs

@Composable
private fun SnmpVlanPane(target: () -> SnmpTarget, scope: kotlinx.coroutines.CoroutineScope) {
    data class Vlan(val id: String, val name: String, val untagged: List<Int>, val tagged: List<Int>)
    var running by remember { mutableStateOf(false) }
    var vlans by remember { mutableStateOf<List<Vlan>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    SnmpActionBar(running, onRun = {
        running = true; error = null; vlans = emptyList()
        scope.launch(Dispatchers.IO) {
            try {
                val t = target()
                val names = SnmpClient.walk(t, SnmpClient.DOT1Q_VLAN_STATIC_NAME).associate { r ->
                    r.oid.substringAfterLast('.') to r.value
                }
                val egress = SnmpClient.walk(t, SnmpClient.DOT1Q_VLAN_STATIC_EGRESS).associate { r ->
                    r.oid.substringAfterLast('.') to parsePortBitmap(r.value)
                }
                val untagged = SnmpClient.walk(t, SnmpClient.DOT1Q_VLAN_STATIC_UNTAGGED).associate { r ->
                    r.oid.substringAfterLast('.') to parsePortBitmap(r.value)
                }
                vlans = names.keys.union(egress.keys).sortedBy { it.toIntOrNull() ?: 0 }.map { id ->
                    val eg = egress[id] ?: emptyList(); val un = untagged[id] ?: emptyList()
                    Vlan(id, names[id] ?: "VLAN $id", un, (eg - un.toSet()))
                }
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            running = false
        }
    }, label = "List VLANs")
    ErrorText(error)
    Spacer(Modifier.height(10.dp))
    Panel(Modifier.fillMaxSize(), title = "VLANs (${vlans.size})", trailing = {
        OutlinedButton(enabled = vlans.isNotEmpty(), onClick = {
            val f = chooseFile("Export CSV", save = true, defaultName = "vlans.csv").firstOrNull() ?: return@OutlinedButton
            f.writeText("vlan,name,untagged_ports,tagged_ports\n" + vlans.joinToString("\n") {
                "${it.id},${it.name},\"${it.untagged.joinToString(",")}\",\"${it.tagged.joinToString(",")}\""
            })
            Toasts.show("Saved ${vlans.size} VLANs to ${f.absolutePath}")
        }) { Text("Export CSV") }
    }) {
        if (vlans.isEmpty() && !running) Empty("Click “List VLANs” to read the switch's VLAN table.")
        Row { listOf("VLAN" to 70, "Name" to 220, "Untagged ports (access)" to 270, "Tagged ports (trunk)" to 260).forEach { (h, w) -> Text(h, Modifier.width(w.dp), fontWeight = FontWeight.SemiBold, fontSize = 12.sp) } }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize()) {
                items(vlans, key = { it.id }) { v ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(v.id, Modifier.width(70.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                        Text(v.name, Modifier.width(220.dp), fontSize = 12.sp, maxLines = 1)
                        Text(compactPorts(v.untagged), Modifier.width(270.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = C.ok)
                        Text(compactPorts(v.tagged), Modifier.width(260.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = C.info)
                    }
                }
            }
        }
    }
}

/** 1,2,3,7,8,9,12 → 1-3,7-9,12. */
private fun compactPorts(ports: List<Int>): String {
    if (ports.isEmpty()) return "—"
    val sorted = ports.sorted()
    val out = mutableListOf<String>()
    var start = sorted.first(); var prev = start
    for (i in 1 until sorted.size) {
        val p = sorted[i]
        if (p == prev + 1) prev = p
        else { out += if (start == prev) "$start" else "$start-$prev"; start = p; prev = p }
    }
    out += if (start == prev) "$start" else "$start-$prev"
    return out.joinToString(",")
}

// ---------- MAC table

@Composable
private fun SnmpMacPane(target: () -> SnmpTarget, scope: kotlinx.coroutines.CoroutineScope) {
    data class Fdb(val mac: String, val vlan: String?, val portIdx: String, val portName: String?, val vendor: String?)
    var running by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<Fdb>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    SnmpActionBar(running, onRun = {
        running = true; error = null; rows = emptyList()
        scope.launch(Dispatchers.IO) {
            try {
                val t = target()
                // Try Q-BRIDGE first (has VLAN), fall back to BRIDGE-MIB.
                val qbridge = runCatching { SnmpClient.walk(t, SnmpClient.DOT1Q_TP_FDB_PORT) }.getOrDefault(emptyList())
                val useQ = qbridge.isNotEmpty()
                val fdb = if (useQ) qbridge else SnmpClient.walk(t, SnmpClient.DOT1D_TP_FDB_PORT)
                val base = if (useQ) SnmpClient.DOT1Q_TP_FDB_PORT else SnmpClient.DOT1D_TP_FDB_PORT
                val portMap = runCatching { SnmpClient.walk(t, SnmpClient.DOT1D_BASE_PORT_IF_INDEX) }.getOrDefault(emptyList())
                    .associate { it.oid.substringAfterLast('.') to it.value }
                val ifNames = runCatching { SnmpClient.walk(t, SnmpClient.IF_DESCR) }.getOrDefault(emptyList())
                    .associate { it.oid.substringAfterLast('.') to it.value }
                rows = fdb.mapNotNull { r ->
                    val suffix = r.oid.removePrefix("$base.").removePrefix(".")
                    val parts = suffix.split(".")
                    val vlan: String?; val macParts: List<String>
                    if (useQ && parts.size >= 7) { vlan = parts[0]; macParts = parts.drop(1).take(6) }
                    else { vlan = null; macParts = parts.take(6) }
                    if (macParts.size != 6) return@mapNotNull null
                    val macNums = macParts.map { it.toIntOrNull() ?: return@mapNotNull null }
                    val mac = macNums.joinToString(":") { "%02X".format(it) }
                    val ifIdx = portMap[r.value] ?: r.value
                    Fdb(mac, vlan, r.value, ifNames[ifIdx], OuiDb.lookup(mac))
                }.sortedWith(compareBy({ it.vlan ?: "" }, { it.portIdx.toIntOrNull() ?: 0 }, { it.mac }))
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            running = false
        }
    }, label = "Read MAC table")
    ErrorText(error)
    var filter by remember { mutableStateOf("") }
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WinTextField(filter, { filter = it }, Modifier.width(300.dp), placeholder = "Filter MAC, VLAN, port or vendor…",
            leading = { androidx.compose.material3.Icon(Icons.Default.Search, null, Modifier.size(14.dp), tint = C.muted) })
        Text("${rows.size} total", fontSize = 12.sp, color = C.muted)
    }
    Spacer(Modifier.height(6.dp))
    val shown = if (filter.isBlank()) rows else rows.filter { r ->
        listOf(r.mac, r.vlan ?: "", r.portIdx, r.portName ?: "", r.vendor ?: "").any { it.contains(filter, true) }
    }
    Panel(Modifier.fillMaxSize(), title = "MAC address table (${shown.size} shown)", trailing = {
        OutlinedButton(enabled = rows.isNotEmpty(), onClick = {
            val f = chooseFile("Export CSV", save = true, defaultName = "mac_table.csv").firstOrNull() ?: return@OutlinedButton
            f.writeText("mac,vlan,port_index,port_name,vendor\n" + rows.joinToString("\n") {
                "${it.mac},${it.vlan ?: ""},${it.portIdx},${it.portName ?: ""},${it.vendor ?: ""}"
            })
            Toasts.show("Saved ${rows.size} rows to ${f.absolutePath}")
        }) { Text("Export CSV") }
    }) {
        Row { listOf("MAC" to 160, "VLAN" to 60, "Port" to 80, "Interface" to 200, "Vendor" to 200).forEach { (h, w) -> Text(h, Modifier.width(w.dp), fontWeight = FontWeight.SemiBold, fontSize = 12.sp) } }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { "${it.vlan}|${it.mac}|${it.portIdx}" }) { r ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(r.mac, Modifier.width(160.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(r.vlan ?: "—", Modifier.width(60.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = C.info)
                        Text(r.portIdx, Modifier.width(80.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(r.portName ?: "—", Modifier.width(200.dp), fontSize = 12.sp, maxLines = 1)
                        Text(r.vendor ?: "—", Modifier.width(200.dp), fontSize = 12.sp, color = C.muted, maxLines = 1)
                    }
                }
            }
        }
    }
}

// ---------- LLDP / CDP via SNMP

@Composable
private fun SnmpNeighbourPane(target: () -> SnmpTarget, scope: kotlinx.coroutines.CoroutineScope) {
    data class Nbr(val proto: String, val portIdx: String, val sysName: String, val portId: String, val portDesc: String, val sysDesc: String, val mgmt: String, val chassis: String)
    var running by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf<List<Nbr>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    SnmpActionBar(running, onRun = {
        running = true; error = null; list = emptyList()
        scope.launch(Dispatchers.IO) {
            try {
                val t = target()
                val out = mutableListOf<Nbr>()
                // LLDP
                val lldpCols = mapOf(
                    "chassis" to SnmpClient.LLDP_REM_CHASSIS_ID,
                    "portId" to SnmpClient.LLDP_REM_PORT_ID,
                    "portDesc" to SnmpClient.LLDP_REM_PORT_DESC,
                    "sysName" to SnmpClient.LLDP_REM_SYS_NAME,
                    "sysDesc" to SnmpClient.LLDP_REM_SYS_DESC,
                )
                try {
                    SnmpClient.walkTable(t, lldpCols).forEach {
                        val idx = it["_index"] ?: ""
                        out += Nbr("LLDP", idx.split(".").getOrNull(1) ?: idx,
                            it["sysName"] ?: "—", it["portId"] ?: "", it["portDesc"] ?: "", it["sysDesc"] ?: "", "", it["chassis"] ?: "")
                    }
                } catch (_: Exception) {}
                // CDP
                val cdpCols = mapOf(
                    "device" to SnmpClient.CDP_CACHE_DEVICE_ID,
                    "port" to SnmpClient.CDP_CACHE_DEVICE_PORT,
                    "platform" to SnmpClient.CDP_CACHE_PLATFORM,
                    "addr" to SnmpClient.CDP_CACHE_ADDRESS,
                )
                try {
                    SnmpClient.walkTable(t, cdpCols).forEach {
                        val idx = it["_index"] ?: ""
                        out += Nbr("CDP", idx.split(".").getOrNull(0) ?: idx,
                            it["device"] ?: "—", it["port"] ?: "", "", it["platform"] ?: "", it["addr"] ?: "", "")
                    }
                } catch (_: Exception) {}
                list = out
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            running = false
        }
    }, label = "Read neighbours")
    ErrorText(error)
    Spacer(Modifier.height(10.dp))
    Panel(Modifier.fillMaxSize(), title = "Neighbours seen by this switch (${list.size})") {
        if (list.isEmpty() && !running) Empty("Query a switch with LLDP or CDP to see directly connected neighbours.")
        Row { listOf("Proto" to 50, "Local port" to 90, "Neighbour" to 220, "Remote port" to 170, "Platform / description" to 300).forEach { (h, w) -> Text(h, Modifier.width(w.dp), fontWeight = FontWeight.SemiBold, fontSize = 12.sp) } }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { "${it.proto}|${it.portIdx}|${it.sysName}|${it.portId}" }) { n ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Box(Modifier.width(50.dp)) { Badge(n.proto, if (n.proto == "LLDP") C.info else Color(0xFFCA8A04)) }
                        Text(n.portIdx, Modifier.width(90.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Text(n.sysName, Modifier.width(220.dp), fontSize = 12.sp, maxLines = 1, fontWeight = FontWeight.Medium)
                        Text(n.portId.ifBlank { n.portDesc }, Modifier.width(170.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                        Text(n.sysDesc, Modifier.width(300.dp), fontSize = 12.sp, color = C.muted, maxLines = 2)
                    }
                }
            }
        }
    }
}

// ---------- OID browser

@Composable
private fun SnmpOidPane(target: () -> SnmpTarget, scope: kotlinx.coroutines.CoroutineScope) {
    var oid by remember { mutableStateOf("1.3.6.1.2.1.1") }
    var mode by remember { mutableStateOf("Walk") }
    var running by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<SnmpRow>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(oid, { oid = it.trim() }, "OID", Modifier.weight(1f))
        Choice(listOf("Get", "Walk"), mode, { mode = it })
        Button(enabled = !running && oid.isNotBlank(), onClick = {
            running = true; error = null; rows = emptyList()
            scope.launch(Dispatchers.IO) {
                try {
                    rows = if (mode == "Get") {
                        SnmpClient.get(target(), oid).map { SnmpRow(it.key, "value", it.value) }
                    } else SnmpClient.walk(target(), oid)
                } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                running = false
            }
        }) { Text(if (running) "Running…" else mode) }
    }
    ErrorText(error)
    Spacer(Modifier.height(10.dp))
    Panel(Modifier.fillMaxSize(), title = "Result (${rows.size} rows)") {
        Row { listOf("OID" to 340, "Type" to 120, "Value" to 460).forEach { (h, w) -> Text(h, Modifier.width(w.dp), fontWeight = FontWeight.SemiBold, fontSize = 12.sp) } }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize()) {
                items(rows, key = { it.oid }) { r ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(r.oid, Modifier.width(340.dp), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        Text(r.type, Modifier.width(120.dp), fontSize = 11.sp, color = C.muted)
                        Text(r.value, Modifier.width(460.dp), fontSize = 11.sp, maxLines = 2)
                    }
                }
            }
        }
    }
}
