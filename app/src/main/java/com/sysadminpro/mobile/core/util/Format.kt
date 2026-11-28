package com.sysadminpro.mobile.core.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Fmt {
    private val dt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    private val dts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val d = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    fun dateTime(t: Long?): String = if (t == null) "—" else synchronized(dt) { dt.format(Date(t)) }
    fun dateTimeSec(t: Long?): String = if (t == null) "—" else synchronized(dts) { dts.format(Date(t)) }
    fun date(t: Long?): String = if (t == null) "—" else synchronized(d) { d.format(Date(t)) }
    fun ago(t: Long?): String {
        if (t == null) return "never"
        val s = (System.currentTimeMillis() - t) / 1000
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60}m ago"
            s < 86400 -> "${s / 3600}h ago"
            else -> "${s / 86400}d ago"
        }
    }
    fun bytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
    }
    fun ms(v: Double?): String = if (v == null || v.isNaN()) "—" else String.format(Locale.US, "%.1f ms", v)
    fun pct(v: Double): String = String.format(Locale.US, "%.1f%%", v)
    fun tags(s: String): List<String> = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    fun cleanHost(h: String): String = h.trim().removePrefix("[").removeSuffix("]")
}
