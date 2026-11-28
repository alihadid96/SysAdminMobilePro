package com.sysadminpro.mobile.feature.network

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.proto.net.PortProbe
import com.sysadminpro.mobile.proto.net.PortState
import com.sysadminpro.mobile.proto.net.ProbeResult
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

@HiltViewModel
class PortTestViewModel @Inject constructor(db: AppDatabase, activity: ActivityLogger) : DiagViewModel(db, activity) {
    val results = MutableStateFlow<List<ProbeResult>>(emptyList())
    val progress = MutableStateFlow(0 to 0)

    fun start(target: String, portSpec: String, tcp: Boolean, udp: Boolean, timeoutMs: Int, concurrency: Int) {
        error.value = null; savedId.value = null
        val host = target.trim()
        if (!validTarget(host)) { error.value = "Enter a valid hostname or IP address"; return }
        val ports = try { PortProbe.parsePorts(portSpec) } catch (e: Exception) { error.value = e.message; return }
        if (!tcp && !udp) { error.value = "Select TCP and/or UDP"; return }
        results.value = emptyList()
        val protos = listOfNotNull(if (tcp) "TCP" else null, if (udp) "UDP" else null)
        progress.value = 0 to ports.size * protos.size
        running.value = true
        job = viewModelScope.launch {
            try {
                val addr = withContext(Dispatchers.IO) { PortProbe.resolve(host) }
                val sem = Semaphore(concurrency.coerceIn(1, 64))
                protos.flatMap { p -> ports.map { p to it } }.map { (proto, port) ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val r = if (proto == "TCP") PortProbe.tcp(host, addr, port, timeoutMs) else PortProbe.udp(host, addr, port, timeoutMs)
                            results.update { (it + r).sortedWith(compareBy({ it.protocol }, { it.port })) }
                            progress.update { (d, t) -> d + 1 to t }
                        }
                    }
                }.awaitAll()
                val list = results.value
                val open = list.count { it.state == PortState.OPEN }
                val summary = "${list.size} probes (${protos.joinToString("+")}) on $host: $open open, ${list.count { it.state == PortState.CLOSED }} closed, " +
                    "${list.count { it.state == PortState.FILTERED }} filtered, ${list.count { it.state == PortState.OPEN_FILTERED }} open|filtered"
                val json = buildJsonObject {
                    put("host", host); put("ip", addr.hostAddress ?: ""); put("timeoutMs", timeoutMs)
                    put("results", buildJsonArray {
                        list.forEach { r -> add(buildJsonObject {
                            put("protocol", r.protocol); put("port", r.port); put("state", r.state.label); put("service", r.service)
                            put("timeMs", r.timeMs ?: -1); put("detail", r.detail)
                        }) }
                    })
                }.toString()
                save("PORT", host, summary, json, true, ActivityType.NETWORK_TOOL)
            } catch (e: java.net.UnknownHostException) {
                error.value = "Cannot resolve $host"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = e.message ?: e.javaClass.simpleName
            } finally { running.value = false }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortTestScreen(initialTarget: String, folderId: Long, connId: Long, vm: PortTestViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    LaunchedEffect(Unit) { vm.bind(folderId, connId) }
    var target by remember { mutableStateOf(initialTarget) }
    var ports by remember { mutableStateOf("22,80,443") }
    var tcp by remember { mutableStateOf(true) }
    var udp by remember { mutableStateOf(false) }
    var timeout by remember { mutableStateOf("1500") }
    var concurrency by remember { mutableStateOf("16") }
    var authorized by remember { mutableStateOf(false) }
    var onlyOpen by remember { mutableStateOf(false) }
    val running by vm.running.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val saved by vm.savedId.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        AppTopBar("Port test", "TCP & UDP reachability", onBack = { nav.popBackStack() })
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(target, { target = it.trim() }, "Hostname or IP address", keyboard = KeyboardType.Uri)
                    Field(ports, { ports = it }, "Ports (e.g. 22,80,443 or 1-1024)", keyboard = KeyboardType.Text,
                        supporting = "Up to ${PortProbe.MAX_PORTS} ports. Presets add to the list.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PortProbe.presets.keys.forEach { p -> AssistChip(onClick = {
                            ports = (PortProbe.parsePortsOrEmpty(ports) + PortProbe.presets.getValue(p)).distinct().joinToString(",")
                            if (p.startsWith("UDP")) udp = true
                        }, label = { Text(p) }) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(tcp, { tcp = !tcp }, label = { Text("TCP") })
                        FilterChip(udp, { udp = !udp }, label = { Text("UDP") })
                        Field(timeout, { timeout = it.filter(Char::isDigit).take(5) }, "Timeout ms", Modifier.weight(1f), keyboard = KeyboardType.Number)
                        Field(concurrency, { concurrency = it.filter(Char::isDigit).take(2) }, "Parallel", Modifier.weight(0.8f), keyboard = KeyboardType.Number)
                    }
                    if (udp) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(10.dp)).padding(10.dp)) {
                        Icon(Icons.Filled.Info, null, tint = MaterialTheme.colorScheme.onSecondaryContainer); Spacer(Modifier.width(8.dp))
                        Text("UDP results can be inconclusive: many UDP services only answer valid requests, and firewalls drop packets silently. " +
                            "No reply is reported as Open|Filtered; Closed needs an ICMP port-unreachable, which hosts often rate-limit.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(authorized, { authorized = it })
                        Text("I own this system or have permission to test it.", style = MaterialTheme.typography.bodySmall)
                    }
                    ErrorText(error)
                    if (running) OutlinedButton(onClick = { vm.stop() }, Modifier.fillMaxWidth()) { Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop") }
                    else Button(onClick = { vm.start(target, ports, tcp, udp, timeout.toIntOrNull()?.coerceIn(200, 30000) ?: 1500, concurrency.toIntOrNull() ?: 16) },
                        enabled = authorized && target.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Start test") }
                    if (running && progress.second > 0) LinearProgressIndicator(progress = { progress.first.toFloat() / progress.second }, modifier = Modifier.fillMaxWidth())
                    if (results.isNotEmpty()) {
                        val counts = PortState.entries.associateWith { s -> results.count { it.state == s } }
                        Text(counts.filter { it.value > 0 }.entries.joinToString(" · ") { "${it.key.label}: ${it.value}" } + "  (${progress.first}/${progress.second})",
                            style = MaterialTheme.typography.labelLarge)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(onlyOpen, { onlyOpen = !onlyOpen }, label = { Text("Only open") })
                            Spacer(Modifier.weight(1f))
                            saved?.let { id -> OutlinedButton(onClick = { nav.navigate(Routes.report("Port test", diagId = id)) }) { Text("Export report") } }
                        }
                    }
                }
            }
            items(results.filter { !onlyOpen || it.state == PortState.OPEN }, key = { it.protocol + it.port }) { r -> ResultRow(r) }
            item { Spacer(Modifier.padding(30.dp)) }
        }
    }
}

@Composable
private fun ResultRow(r: ProbeResult) {
    val color = when (r.state) {
        PortState.OPEN -> Color(0xFF22C55E); PortState.CLOSED -> Color(0xFFEF4444); PortState.FILTERED -> Color(0xFFF97316)
        PortState.OPEN_FILTERED -> Color(0xFFEAB308); PortState.UNKNOWN -> Color(0xFF64748B)
    }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp)).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(r.protocol, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
            color = if (r.protocol == "TCP") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary, modifier = Modifier.width(34.dp))
        Text("${r.port}", fontFamily = FontFamily.Monospace, modifier = Modifier.width(56.dp))
        Column(Modifier.weight(1f)) {
            Text(r.service.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall)
            Text(r.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(r.state.label, color = color, style = MaterialTheme.typography.labelLarge)
            r.timeMs?.let { Text("$it ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
