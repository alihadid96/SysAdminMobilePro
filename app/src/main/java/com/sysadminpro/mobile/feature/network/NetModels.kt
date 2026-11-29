package com.sysadminpro.mobile.feature.network

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

object Limits {
    const val MAX_PING_COUNT = 1000
    const val MIN_PING_INTERVAL = 0.2
    const val MAX_HOPS = 30
    const val MAX_MTR_ROUNDS = 3600
}

@Serializable
data class PingReply(val seq: Int, val timeMs: Double?, val ttl: Int?, val raw: String)

@Serializable
data class PingStats(
    val sent: Int = 0, val received: Int = 0, val lossPct: Double = 0.0,
    val minMs: Double? = null, val maxMs: Double? = null, val avgMs: Double? = null, val stdDevMs: Double? = null,
) {
    companion object {
        fun from(replies: List<PingReply>, sent: Int): PingStats {
            val times = replies.mapNotNull { it.timeMs }
            val avg = times.takeIf { it.isNotEmpty() }?.average()
            val sd = avg?.let { a -> sqrt(times.sumOf { (it - a) * (it - a) } / times.size) }
            val s = maxOf(sent, replies.size)
            return PingStats(s, times.size, if (s == 0) 0.0 else (s - times.size) * 100.0 / s,
                times.minOrNull(), times.maxOrNull(), avg, sd)
        }
    }
}

sealed class PingEvent {
    data class Line(val text: String) : PingEvent()
    data class Reply(val reply: PingReply) : PingEvent()
    data class Done(val exitCode: Int) : PingEvent()
}

@Serializable
data class Hop(
    val ttl: Int, val ip: String? = null, val hostname: String? = null, val rttMs: List<Double> = emptyList(),
    val timedOut: Boolean = false, val reached: Boolean = false,
) {
    val avg: Double? get() = rttMs.takeIf { it.isNotEmpty() }?.average()
}

@Serializable
data class MtrHop(
    val ttl: Int, val ip: String?, val hostname: String? = null, val sent: Int = 0, val received: Int = 0,
    val last: Double? = null, val best: Double? = null, val worst: Double? = null, val sum: Double = 0.0,
) {
    val loss: Double get() = if (sent == 0) 0.0 else (sent - received) * 100.0 / sent
    val avg: Double? get() = if (received == 0) null else sum / received
}

@Serializable
data class PortResult(val host: String, val port: Int, val open: Boolean, val timeMs: Long, val error: String? = null, val banner: String = "")

@Serializable
data class HttpResult(
    val url: String, val status: Int, val message: String, val timeMs: Long, val headers: Map<String, String>,
    val tlsProtocol: String? = null, val cipher: String? = null, val error: String? = null, val redirect: String? = null,
)

@Serializable
data class CertInfo(
    val subject: String, val issuer: String, val notBefore: Long, val notAfter: Long, val serial: String,
    val sigAlg: String, val keyAlg: String, val keySize: Int, val sans: List<String>, val sha256: String,
)

@Serializable
data class SslResult(
    val host: String, val port: Int, val trusted: Boolean, val trustError: String? = null, val hostnameMatch: Boolean,
    val protocol: String? = null, val cipher: String? = null, val chain: List<CertInfo> = emptyList(),
    val protocolSupport: Map<String, String> = emptyMap(), val error: String? = null,
) {
    val daysLeft: Long? get() = chain.firstOrNull()?.let { (it.notAfter - System.currentTimeMillis()) / 86_400_000L }
}

@Serializable
data class LocalNetInfo(
    val transport: String, val interfaceName: String?, val addresses: List<String>, val gateway: List<String>,
    val dns: List<String>, val interfaces: List<String>,
)

