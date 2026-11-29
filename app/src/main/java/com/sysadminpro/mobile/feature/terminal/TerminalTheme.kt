package com.sysadminpro.mobile.feature.terminal

/** Shared with the Windows app: transport interface and colour palettes. */
interface TerminalClient {
    fun write(data: ByteArray)
    fun resize(cols: Int, rows: Int)
}

data class TermPalette(val name: String, val bg: Int, val fg: Int, val cursor: Int, val ansi: IntArray)

object TermThemes {
    private fun c(hex: Long) = hex.toInt()
    private val xterm = intArrayOf(
        c(0xFF000000), c(0xFFCD3131), c(0xFF0DBC79), c(0xFFE5E510), c(0xFF2472C8), c(0xFFBC3FBC), c(0xFF11A8CD), c(0xFFE5E5E5),
        c(0xFF666666), c(0xFFF14C4C), c(0xFF23D18B), c(0xFFF5F543), c(0xFF3B8EEA), c(0xFFD670D6), c(0xFF29B8DB), c(0xFFFFFFFF),
    )
    val all = listOf(
        TermPalette("midnight", c(0xFF0A0F1A), c(0xFFD6E2F0), c(0xFF22D3EE), xterm),
        TermPalette("solarized", c(0xFF002B36), c(0xFF93A1A1), c(0xFFB58900), intArrayOf(
            c(0xFF073642), c(0xFFDC322F), c(0xFF859900), c(0xFFB58900), c(0xFF268BD2), c(0xFFD33682), c(0xFF2AA198), c(0xFFEEE8D5),
            c(0xFF002B36), c(0xFFCB4B16), c(0xFF586E75), c(0xFF657B83), c(0xFF839496), c(0xFF6C71C4), c(0xFF93A1A1), c(0xFFFDF6E3))),
        TermPalette("matrix", c(0xFF000000), c(0xFF33FF66), c(0xFF33FF66), xterm),
        TermPalette("light", c(0xFFFAFAFA), c(0xFF1F2328), c(0xFF0969DA), intArrayOf(
            c(0xFF24292F), c(0xFFCF222E), c(0xFF116329), c(0xFF4D2D00), c(0xFF0969DA), c(0xFF8250DF), c(0xFF1B7C83), c(0xFF6E7781),
            c(0xFF57606A), c(0xFFA40E26), c(0xFF1A7F37), c(0xFF633C01), c(0xFF218BFF), c(0xFFA475F9), c(0xFF3192AA), c(0xFF8C959F))),
    )
    fun byName(n: String) = all.firstOrNull { it.name == n } ?: all[0]

    /** xterm 256-colour palette entry. */
    fun color256(i: Int, p: TermPalette): Int {
        if (i < 16) return p.ansi[i]
        if (i < 232) {
            val v = i - 16
            val steps = intArrayOf(0, 95, 135, 175, 215, 255)
            return (0xFF shl 24) or (steps[v / 36] shl 16) or (steps[(v / 6) % 6] shl 8) or steps[v % 6]
        }
        val g = 8 + (i - 232) * 10
        return (0xFF shl 24) or (g shl 16) or (g shl 8) or g
    }
}

