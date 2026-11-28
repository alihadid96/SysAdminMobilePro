package com.sysadminpro.mobile.feature.terminal

/**
 * VT100 / xterm-compatible terminal emulator core.
 * Supports cursor addressing, scroll regions, insert/delete, erase, SGR (16/256/true colour),
 * alternate screen, DEC line drawing, application cursor keys, bracketed paste, DSR/DA replies,
 * tab stops, scrollback and resizing. Thread-safe: all mutations happen under the instance lock.
 */
class TerminalEmulator(
    cols: Int,
    rows: Int,
    private val scrollbackMax: Int = 3000,
) {
    var onResponse: (ByteArray) -> Unit = {}

    class Row(cols: Int) {
        var ch = IntArray(cols) { 32 }
        var fg = IntArray(cols) { DEFAULT }
        var bg = IntArray(cols) { DEFAULT }
        var at = IntArray(cols)
        var wrapped = false

        fun resize(n: Int) {
            if (n == ch.size) return
            ch = ch.copyOf(n).also { for (i in ch.size until n) it[i] = 32 }
            fg = fg.copyOf(n).also { for (i in fg.size until n) it[i] = DEFAULT }
            bg = bg.copyOf(n).also { for (i in bg.size until n) it[i] = DEFAULT }
            at = at.copyOf(n)
        }

        fun clear(from: Int, to: Int, bgColor: Int) {
            for (i in from.coerceAtLeast(0) until to.coerceAtMost(ch.size)) {
                ch[i] = 32; fg[i] = DEFAULT; bg[i] = bgColor; at[i] = 0
            }
        }

        fun copy(): Row = Row(0).also { r -> r.ch = ch.copyOf(); r.fg = fg.copyOf(); r.bg = bg.copyOf(); r.at = at.copyOf(); r.wrapped = wrapped }

        fun copyCell(src: Int, dst: Int) {
            ch[dst] = ch[src]; fg[dst] = fg[src]; bg[dst] = bg[src]; at[dst] = at[src]
        }

        fun text(): String {
            val sb = StringBuilder()
            for (c in ch) if (c != WIDE_TAIL) sb.appendCodePoint(c)
            return sb.toString().trimEnd()
        }
    }

    var cols = cols; private set
    var rows = rows; private set

    private var main = Array(rows) { Row(cols) }
    private var alt = Array(rows) { Row(cols) }
    var screen = main; private set
    val scrollback = ArrayDeque<Row>()
    var isAltScreen = false; private set

    var cursorX = 0; private set
    var cursorY = 0; private set
    var cursorVisible = true; private set
    var appCursorKeys = false; private set
    var bracketedPaste = false; private set
    /** Mouse tracking mode requested by the application: 0 (off), 9, 1000, 1002 or 1003. */
    var mouseTracking = 0; private set
    var mouseSgr = false; private set
    var appKeypad = false; private set
    var title: String = ""; private set
    var onTitle: (String) -> Unit = {}
    var onBell: () -> Unit = {}

    private var fgColor = DEFAULT
    private var bgColor = DEFAULT
    private var attrs = 0
    private var scrollTop = 0
    private var scrollBottom = rows - 1
    private var autoWrap = true
    private var wrapPending = false
    private var originMode = false
    private var insertMode = false
    private var tabs = BooleanArray(cols) { it % 8 == 0 }
    private var g0Graphics = false
    private var g1Graphics = false
    private var useG1 = false
    private var lastChar = 32

    private data class Saved(val x: Int, val y: Int, val fg: Int, val bg: Int, val at: Int, val origin: Boolean, val g0: Boolean)
    private var saved = Saved(0, 0, DEFAULT, DEFAULT, 0, false, false)

    // Parser state
    private var state = S_GROUND
    private val params = IntArray(32)
    private var paramCount = 0
    private var paramStarted = false
    private var privateMarker = 0.toChar()
    private var intermediate = 0.toChar()
    private val osc = StringBuilder()
    private var charsetTarget = 0
    private var utf8Remaining = 0
    private var utf8Code = 0

    @Synchronized
    fun append(data: ByteArray, len: Int = data.size) {
        for (i in 0 until len) {
            val b = data[i].toInt() and 0xFF
            if (utf8Remaining > 0) {
                if (b and 0xC0 == 0x80) {
                    utf8Code = (utf8Code shl 6) or (b and 0x3F)
                    utf8Remaining--
                    if (utf8Remaining == 0) process(utf8Code)
                    continue
                } else {
                    utf8Remaining = 0
                    process(0xFFFD)
                }
            }
            when {
                b < 0x80 -> process(b)
                b and 0xE0 == 0xC0 -> { utf8Code = b and 0x1F; utf8Remaining = 1 }
                b and 0xF0 == 0xE0 -> { utf8Code = b and 0x0F; utf8Remaining = 2 }
                b and 0xF8 == 0xF0 -> { utf8Code = b and 0x07; utf8Remaining = 3 }
                else -> process(0xFFFD)
            }
        }
    }

    private fun process(c: Int) {
        // C0 controls are executed in most states
        if (c < 0x20 && state != S_OSC && state != S_DCS) {
            when (c) {
                0x1B -> { state = S_ESC; intermediate = 0.toChar(); return }
                0x07 -> { onBell(); return }
                0x08 -> { if (cursorX > 0) cursorX--; wrapPending = false; return }
                0x09 -> { tab(); return }
                0x0A, 0x0B, 0x0C -> { lineFeed(); return }
                0x0D -> { cursorX = 0; wrapPending = false; return }
                0x0E -> { useG1 = true; return }
                0x0F -> { useG1 = false; return }
                0x18, 0x1A -> { state = S_GROUND; return }
                else -> return
            }
        }
        when (state) {
            S_GROUND -> printChar(c)
            S_ESC -> escape(c)
            S_CSI -> csi(c)
            S_OSC -> oscChar(c)
            S_OSC_ESC -> { if (c == '\\'.code) finishOsc(); state = S_GROUND }
            S_CHARSET -> {
                val graphics = c == '0'.code
                if (charsetTarget == 0) g0Graphics = graphics else g1Graphics = graphics
                state = S_GROUND
            }
            S_HASH -> {
                if (c == '8'.code) for (r in screen) for (x in 0 until cols) { r.ch[x] = 'E'.code; r.fg[x] = DEFAULT; r.bg[x] = DEFAULT; r.at[x] = 0 }
                state = S_GROUND
            }
            S_DCS -> { if (c == 0x1B) state = S_DCS_ESC }
            S_DCS_ESC -> state = if (c == '\\'.code) S_GROUND else S_DCS
        }
    }

    private fun escape(c: Int) {
        state = S_GROUND
        when (c.toChar()) {
            '[' -> { state = S_CSI; paramCount = 0; paramStarted = false; params.fill(0); privateMarker = 0.toChar(); intermediate = 0.toChar() }
            ']' -> { state = S_OSC; osc.setLength(0) }
            'P' -> state = S_DCS
            '(' -> { state = S_CHARSET; charsetTarget = 0 }
            ')' -> { state = S_CHARSET; charsetTarget = 1 }
            '*', '+' -> { state = S_CHARSET; charsetTarget = 2 }
            '#' -> state = S_HASH
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'D' -> lineFeed()
            'E' -> { cursorX = 0; lineFeed() }
            'M' -> reverseIndex()
            'H' -> if (cursorX < cols) tabs[cursorX] = true
            'c' -> reset()
            '=' -> appKeypad = true
            '>' -> appKeypad = false
            '\\', 'N', 'O' -> {}
            else -> {}
        }
    }

    private fun oscChar(c: Int) {
        when (c) {
            0x07 -> { finishOsc(); state = S_GROUND }
            0x1B -> state = S_OSC_ESC
            else -> if (osc.length < 4096) osc.appendCodePoint(c)
        }
    }

    private fun finishOsc() {
        val s = osc.toString()
        val idx = s.indexOf(';')
        if (idx > 0) {
            val code = s.substring(0, idx)
            if (code == "0" || code == "2") { title = s.substring(idx + 1); onTitle(title) }
        }
    }

    private fun csi(c: Int) {
        val ch = c.toChar()
        when {
            ch in '0'..'9' -> {
                if (paramCount == 0) paramCount = 1
                val i = paramCount - 1
                if (params[i] < 100000) params[i] = params[i] * 10 + (c - '0'.code)
                paramStarted = true
            }
            ch == ';' || ch == ':' -> { if (paramCount == 0) paramCount = 1; if (paramCount < params.size) paramCount++ }
            ch == '?' || ch == '>' || ch == '=' || ch == '<' -> privateMarker = ch
            c in 0x20..0x2F -> intermediate = ch
            c in 0x40..0x7E -> { state = S_GROUND; dispatchCsi(ch) }
            else -> state = S_GROUND
        }
    }

    private fun p(i: Int, def: Int): Int = if (i < paramCount && params[i] != 0) params[i] else def
    private fun pRaw(i: Int): Int = if (i < paramCount) params[i] else 0

    private fun dispatchCsi(f: Char) {
        if (intermediate == '!' && f == 'p') { softReset(); return }
        if (intermediate != 0.toChar()) return // e.g. DECSCUSR "CSI Ps SP q": ignore
        if (privateMarker == '?') { when (f) { 'h' -> setPrivateModes(true); 'l' -> setPrivateModes(false) }; return }
        if (privateMarker == '>') { if (f == 'c') respond("\u001b[>0;276;0c"); return }
        if (privateMarker != 0.toChar()) return
        when (f) {
            '@' -> insertChars(p(0, 1))
            'A' -> { cursorY = (cursorY - p(0, 1)).coerceAtLeast(if (cursorY >= scrollTop) scrollTop else 0); wrapPending = false }
            'B', 'e' -> { cursorY = (cursorY + p(0, 1)).coerceAtMost(if (cursorY <= scrollBottom) scrollBottom else rows - 1); wrapPending = false }
            'C', 'a' -> { cursorX = (cursorX + p(0, 1)).coerceAtMost(cols - 1); wrapPending = false }
            'D' -> { cursorX = (cursorX - p(0, 1)).coerceAtLeast(0); wrapPending = false }
            'E' -> { cursorX = 0; cursorY = (cursorY + p(0, 1)).coerceAtMost(rows - 1); wrapPending = false }
            'F' -> { cursorX = 0; cursorY = (cursorY - p(0, 1)).coerceAtLeast(0); wrapPending = false }
            'G', '`' -> { cursorX = (p(0, 1) - 1).coerceIn(0, cols - 1); wrapPending = false }
            'H', 'f' -> setCursor(p(1, 1) - 1, p(0, 1) - 1)
            'I' -> repeat(p(0, 1)) { tab() }
            'Z' -> repeat(p(0, 1)) { backTab() }
            'J' -> eraseDisplay(pRaw(0))
            'K' -> eraseLine(pRaw(0))
            'L' -> insertLines(p(0, 1))
            'M' -> deleteLines(p(0, 1))
            'P' -> deleteChars(p(0, 1))
            'S' -> scrollUp(p(0, 1))
            'T' -> scrollDown(p(0, 1))
            'X' -> { val n = p(0, 1); screen[cursorY].clear(cursorX, cursorX + n, bgColor); wrapPending = false }
            'b' -> repeat(p(0, 1).coerceAtMost(cols * rows)) { printChar(lastChar) }
            'c' -> respond("\u001b[?1;2c")
            'd' -> setCursor(cursorX, p(0, 1) - 1)
            'g' -> when (pRaw(0)) { 0 -> if (cursorX < cols) tabs[cursorX] = false; 3 -> tabs.fill(false) }
            'h' -> if (pRaw(0) == 4) insertMode = true
            'l' -> if (pRaw(0) == 4) insertMode = false
            'm' -> sgr()
            'n' -> when (pRaw(0)) {
                5 -> respond("\u001b[0n")
                6 -> respond("\u001b[${(if (originMode) cursorY - scrollTop else cursorY) + 1};${cursorX + 1}R")
            }
            'r' -> {
                val top = p(0, 1) - 1
                val bot = p(1, rows) - 1
                if (top < bot && bot < rows) { scrollTop = top; scrollBottom = bot }
                else { scrollTop = 0; scrollBottom = rows - 1 }
                setCursor(0, 0)
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            else -> {}
        }
    }

    private fun setPrivateModes(on: Boolean) {
        val n = if (paramCount == 0) 1 else paramCount
        for (i in 0 until n) {
            when (params[i]) {
                1 -> appCursorKeys = on
                6 -> { originMode = on; setCursor(0, 0) }
                7 -> autoWrap = on
                25 -> cursorVisible = on
                47, 1047 -> switchScreen(on, clear = on && params[i] == 1047)
                1048 -> if (on) saveCursor() else restoreCursor()
                1049 -> if (on) { saveCursor(); switchScreen(true, clear = true) } else { switchScreen(false, false); restoreCursor() }
                2004 -> bracketedPaste = on
                9, 1000, 1002, 1003 -> mouseTracking = if (on) params[i] else 0
                1006 -> mouseSgr = on
            }
        }
    }

    private fun switchScreen(toAlt: Boolean, clear: Boolean) {
        if (toAlt == isAltScreen) { if (clear && toAlt) for (r in alt) r.clear(0, cols, DEFAULT); return }
        isAltScreen = toAlt
        screen = if (toAlt) alt else main
        if (toAlt && clear) for (r in alt) r.clear(0, cols, DEFAULT)
        scrollTop = 0; scrollBottom = rows - 1
    }

    private fun sgr() {
        if (paramCount == 0) { fgColor = DEFAULT; bgColor = DEFAULT; attrs = 0; return }
        var i = 0
        while (i < paramCount) {
            when (val v = params[i]) {
                0 -> { fgColor = DEFAULT; bgColor = DEFAULT; attrs = 0 }
                1 -> attrs = attrs or BOLD
                2 -> attrs = attrs or DIM
                3 -> attrs = attrs or ITALIC
                4 -> attrs = attrs or UNDERLINE
                5, 6 -> attrs = attrs or BLINK
                7 -> attrs = attrs or INVERSE
                8 -> attrs = attrs or HIDDEN
                9 -> attrs = attrs or STRIKE
                21, 22 -> attrs = attrs and (BOLD or DIM).inv()
                23 -> attrs = attrs and ITALIC.inv()
                24 -> attrs = attrs and UNDERLINE.inv()
                25 -> attrs = attrs and BLINK.inv()
                27 -> attrs = attrs and INVERSE.inv()
                28 -> attrs = attrs and HIDDEN.inv()
                29 -> attrs = attrs and STRIKE.inv()
                in 30..37 -> fgColor = v - 30
                39 -> fgColor = DEFAULT
                in 40..47 -> bgColor = v - 40
                49 -> bgColor = DEFAULT
                in 90..97 -> fgColor = v - 90 + 8
                in 100..107 -> bgColor = v - 100 + 8
                38, 48 -> {
                    val mode = pRaw(i + 1)
                    var color = DEFAULT
                    if (mode == 5) { color = pRaw(i + 2).coerceIn(0, 255); i += 2 }
                    else if (mode == 2) {
                        color = TRUECOLOR or ((pRaw(i + 2) and 0xFF) shl 16) or ((pRaw(i + 3) and 0xFF) shl 8) or (pRaw(i + 4) and 0xFF)
                        i += 4
                    }
                    if (v == 38) fgColor = color else bgColor = color
                }
            }
            i++
        }
    }

    private fun printChar(cp: Int) {
        var c = cp
        val graphics = if (useG1) g1Graphics else g0Graphics
        if (graphics && c in 0x5F..0x7E) c = LINE_DRAWING[c - 0x5F].code
        val w = charWidth(c)
        if (w == 0) return // combining marks are not composed; skip to keep the grid aligned
        if (w == 2 && cursorX >= cols - 1 && autoWrap) { if (cols < 2) return; wrapPending = true }
        if (wrapPending && autoWrap) {
            screen[cursorY].wrapped = true
            cursorX = 0
            lineFeed()
        }
        wrapPending = false
        val row = screen[cursorY]
        if (insertMode) for (x in cols - 1 downTo cursorX + 1) row.copyCell(x - 1, x)
        row.ch[cursorX] = c; row.fg[cursorX] = fgColor; row.bg[cursorX] = bgColor; row.at[cursorX] = attrs
        lastChar = c
        if (w == 2 && cursorX < cols - 1) {
            cursorX++
            row.ch[cursorX] = WIDE_TAIL; row.fg[cursorX] = fgColor; row.bg[cursorX] = bgColor; row.at[cursorX] = attrs
        }
        if (cursorX >= cols - 1) wrapPending = true else cursorX++
    }

    private fun softReset() {
        cursorVisible = true; originMode = false; autoWrap = true; insertMode = false; appCursorKeys = false; appKeypad = false
        scrollTop = 0; scrollBottom = rows - 1; fgColor = DEFAULT; bgColor = DEFAULT; attrs = 0
        g0Graphics = false; g1Graphics = false; useG1 = false; wrapPending = false
        saved = Saved(0, 0, DEFAULT, DEFAULT, 0, false, false)
    }

    /**
     * Encodes a mouse event for the application, or returns null when mouse reporting is off.
     * [button]: 0 left, 1 middle, 2 right, 64 wheel up, 65 wheel down. Coordinates are 0-based cells.
     */
    @Synchronized
    fun encodeMouse(button: Int, col: Int, row: Int, press: Boolean, motion: Boolean = false): String? {
        if (mouseTracking == 0) return null
        if (motion && mouseTracking < 1002) return null
        if (mouseTracking == 9 && !press) return null
        val x = col.coerceIn(0, cols - 1) + 1
        val y = row.coerceIn(0, rows - 1) + 1
        var b = button + if (motion) 32 else 0
        return if (mouseSgr) "\u001b[<$b;$x;${y}${if (press) 'M' else 'm'}"
        else {
            if (!press) b = 3
            if (x > 223 || y > 223) null else "\u001b[M" + (32 + b).toChar() + (32 + x).toChar() + (32 + y).toChar()
        }
    }

    /** Deep copy of the visible state (screens, cursor, modes) without scrollback. */
    @Synchronized
    fun snapshot(): TerminalEmulator = TerminalEmulator(cols, rows, 0).also { it.copyStateFrom(this) }

    /** Replaces this emulator's visible state with [other]'s, keeping local scrollback. */
    fun copyFrom(other: TerminalEmulator) {
        val o = other.snapshot()
        synchronized(this) { copyStateFrom(o) }
    }

    private fun copyStateFrom(o: TerminalEmulator) {
        cols = o.cols; rows = o.rows
        main = Array(o.main.size) { o.main[it].copy() }
        alt = Array(o.alt.size) { o.alt[it].copy() }
        isAltScreen = o.isAltScreen
        screen = if (isAltScreen) alt else main
        cursorX = o.cursorX; cursorY = o.cursorY; cursorVisible = o.cursorVisible
        appCursorKeys = o.appCursorKeys; bracketedPaste = o.bracketedPaste; appKeypad = o.appKeypad
        mouseTracking = o.mouseTracking; mouseSgr = o.mouseSgr
        if (title != o.title) { title = o.title; onTitle(title) }
        fgColor = o.fgColor; bgColor = o.bgColor; attrs = o.attrs
        scrollTop = o.scrollTop; scrollBottom = o.scrollBottom
        autoWrap = o.autoWrap; wrapPending = o.wrapPending; originMode = o.originMode; insertMode = o.insertMode
        tabs = o.tabs.copyOf(); g0Graphics = o.g0Graphics; g1Graphics = o.g1Graphics; useG1 = o.useG1; lastChar = o.lastChar
        saved = o.saved
        state = o.state; o.params.copyInto(params); paramCount = o.paramCount; paramStarted = o.paramStarted
        privateMarker = o.privateMarker; intermediate = o.intermediate
        osc.setLength(0); osc.append(o.osc); charsetTarget = o.charsetTarget
        utf8Remaining = o.utf8Remaining; utf8Code = o.utf8Code
        scrollback.forEach { it.resize(cols) }
    }

    private fun tab() {
        var x = cursorX + 1
        while (x < cols - 1 && !tabs[x]) x++
        cursorX = x.coerceAtMost(cols - 1); wrapPending = false
    }

    private fun backTab() {
        var x = cursorX - 1
        while (x > 0 && !tabs[x]) x--
        cursorX = x.coerceAtLeast(0); wrapPending = false
    }

    private fun setCursor(x: Int, y: Int) {
        cursorX = x.coerceIn(0, cols - 1)
        cursorY = if (originMode) (y + scrollTop).coerceIn(scrollTop, scrollBottom) else y.coerceIn(0, rows - 1)
        wrapPending = false
    }

    private fun lineFeed() {
        wrapPending = false
        if (cursorY == scrollBottom) scrollUp(1) else if (cursorY < rows - 1) cursorY++
    }

    private fun reverseIndex() {
        wrapPending = false
        if (cursorY == scrollTop) scrollDown(1) else if (cursorY > 0) cursorY--
    }

    private fun scrollUp(n: Int) {
        repeat(n.coerceAtMost(scrollBottom - scrollTop + 1)) {
            val top = screen[scrollTop]
            if (scrollTop == 0 && !isAltScreen) {
                scrollback.addLast(top)
                while (scrollback.size > scrollbackMax) scrollback.removeFirst()
            }
            for (y in scrollTop until scrollBottom) screen[y] = screen[y + 1]
            screen[scrollBottom] = Row(cols).also { it.clear(0, cols, bgColor) }
        }
    }

    private fun scrollDown(n: Int) {
        repeat(n.coerceAtMost(scrollBottom - scrollTop + 1)) {
            for (y in scrollBottom downTo scrollTop + 1) screen[y] = screen[y - 1]
            screen[scrollTop] = Row(cols).also { it.clear(0, cols, bgColor) }
        }
    }

    private fun insertLines(n: Int) {
        if (cursorY < scrollTop || cursorY > scrollBottom) return
        val saveTop = scrollTop
        scrollTop = cursorY; scrollDown(n); scrollTop = saveTop
        cursorX = 0; wrapPending = false
    }

    private fun deleteLines(n: Int) {
        if (cursorY < scrollTop || cursorY > scrollBottom) return
        val saveTop = scrollTop
        val wasAlt = isAltScreen
        isAltScreen = true // never push deleted lines into scrollback
        scrollTop = cursorY; scrollUp(n); scrollTop = saveTop
        isAltScreen = wasAlt
        cursorX = 0; wrapPending = false
    }

    private fun insertChars(n: Int) {
        val row = screen[cursorY]
        val count = n.coerceAtMost(cols - cursorX)
        for (x in cols - 1 downTo cursorX + count) row.copyCell(x - count, x)
        row.clear(cursorX, cursorX + count, bgColor)
        wrapPending = false
    }

    private fun deleteChars(n: Int) {
        val row = screen[cursorY]
        val count = n.coerceAtMost(cols - cursorX)
        for (x in cursorX until cols - count) row.copyCell(x + count, x)
        row.clear(cols - count, cols, bgColor)
        wrapPending = false
    }

    private fun eraseLine(mode: Int) {
        val row = screen[cursorY]
        when (mode) {
            0 -> row.clear(cursorX, cols, bgColor)
            1 -> row.clear(0, cursorX + 1, bgColor)
            2 -> row.clear(0, cols, bgColor)
        }
        wrapPending = false
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> { eraseLine(0); for (y in cursorY + 1 until rows) screen[y].clear(0, cols, bgColor) }
            1 -> { for (y in 0 until cursorY) screen[y].clear(0, cols, bgColor); eraseLine(1) }
            2 -> for (r in screen) r.clear(0, cols, bgColor)
            3 -> { for (r in screen) r.clear(0, cols, bgColor); scrollback.clear() }
        }
        wrapPending = false
    }

    private fun saveCursor() { saved = Saved(cursorX, cursorY, fgColor, bgColor, attrs, originMode, g0Graphics) }

    private fun restoreCursor() {
        cursorX = saved.x.coerceIn(0, cols - 1); cursorY = saved.y.coerceIn(0, rows - 1)
        fgColor = saved.fg; bgColor = saved.bg; attrs = saved.at; originMode = saved.origin; g0Graphics = saved.g0
        wrapPending = false
    }

    @Synchronized
    fun reset() {
        main = Array(rows) { Row(cols) }; alt = Array(rows) { Row(cols) }; screen = main; isAltScreen = false
        cursorX = 0; cursorY = 0; fgColor = DEFAULT; bgColor = DEFAULT; attrs = 0
        scrollTop = 0; scrollBottom = rows - 1; autoWrap = true; wrapPending = false; originMode = false
        insertMode = false; appCursorKeys = false; bracketedPaste = false; cursorVisible = true
        mouseTracking = 0; mouseSgr = false; appKeypad = false
        g0Graphics = false; g1Graphics = false; useG1 = false
        tabs = BooleanArray(cols) { it % 8 == 0 }
    }

    @Synchronized
    fun resize(newCols: Int, newRows: Int) {
        if (newCols < 2 || newRows < 2 || (newCols == cols && newRows == rows)) return
        fun resizeScreen(old: Array<Row>, isMain: Boolean): Array<Row> {
            val list = old.toMutableList()
            list.forEach { it.resize(newCols) }
            var cy = if (old === screen) cursorY else rows - 1
            if (newRows < rows) {
                // Drop blank lines from the bottom first, then push top lines to scrollback.
                while (list.size > newRows && list.size - 1 > cy && list.last().text().isEmpty()) list.removeAt(list.size - 1)
                while (list.size > newRows) {
                    val r = list.removeAt(0)
                    if (isMain) { scrollback.addLast(r); while (scrollback.size > scrollbackMax) scrollback.removeFirst() }
                    cy--
                }
            } else {
                while (list.size < newRows) list.add(Row(newCols))
            }
            if (old === screen) cursorY = cy.coerceIn(0, newRows - 1)
            return list.toTypedArray()
        }
        val wasAlt = isAltScreen
        main = resizeScreen(main, true)
        alt = resizeScreen(alt, false)
        scrollback.forEach { it.resize(newCols) }
        screen = if (wasAlt) alt else main
        cols = newCols; rows = newRows
        cursorX = cursorX.coerceIn(0, cols - 1)
        cursorY = cursorY.coerceIn(0, rows - 1)
        scrollTop = 0; scrollBottom = rows - 1
        tabs = BooleanArray(cols) { it % 8 == 0 }
        wrapPending = false
    }

    /** Row at visible line [y] when scrolled back by [offset] lines. */
    fun rowAt(y: Int, offset: Int): Row {
        val idx = y - offset
        return if (idx >= 0) screen[idx] else scrollback.elementAtOrNull(scrollback.size + idx) ?: Row(cols)
    }

    /** Text between two visible cells (inclusive, row-major) at scroll [offset]; wrapped rows are joined. */
    @Synchronized
    fun textRange(r1: Int, c1: Int, r2: Int, c2: Int, offset: Int): String {
        val (sr, sc, er, ec) = if (r1 < r2 || (r1 == r2 && c1 <= c2)) listOf(r1, c1, r2, c2) else listOf(r2, c2, r1, c1)
        val sb = StringBuilder()
        for (y in sr..er) {
            val row = rowAt(y, offset)
            val from = if (y == sr) sc else 0
            val to = if (y == er) ec else row.ch.size - 1
            val line = StringBuilder()
            for (x in from..to.coerceAtMost(row.ch.size - 1)) { val c = row.ch[x]; if (c != WIDE_TAIL) line.appendCodePoint(c) }
            sb.append(if (y == er) line else line.toString().trimEnd())
            if (y != er && !row.wrapped) sb.append('\n')
        }
        return sb.toString()
    }

    @Synchronized
    fun screenText(): String = screen.joinToString("\n") { it.text() }.trimEnd()

    @Synchronized
    fun transcript(): String {
        val sb = StringBuilder()
        scrollback.forEach { sb.append(it.text()).append('\n') }
        main.forEach { sb.append(it.text()).append('\n') }
        return sb.toString().trimEnd()
    }

    private fun respond(s: String) = onResponse(s.toByteArray())

    companion object {
        const val DEFAULT = -1
        /** Placeholder stored in the right half of a double-width character. */
        const val WIDE_TAIL = 0

        /** Display width of a code point: 0 for combining marks, 2 for East Asian wide/emoji, else 1. */
        fun charWidth(c: Int): Int = when {
            c < 0x300 -> 1
            c in 0x0300..0x036F || c in 0x0483..0x0489 || c in 0x0591..0x05BD || c in 0x0610..0x061A || c in 0x064B..0x065F ||
                c in 0x1AB0..0x1AFF || c in 0x1DC0..0x1DFF || c in 0x200B..0x200F || c in 0x20D0..0x20FF || c in 0xFE00..0xFE0F ||
                c in 0xFE20..0xFE2F || c == 0x200D -> 0
            c in 0x1100..0x115F || c in 0x2E80..0x303E || c in 0x3041..0x33FF || c in 0x3400..0x4DBF || c in 0x4E00..0x9FFF ||
                c in 0xA000..0xA4CF || c in 0xAC00..0xD7A3 || c in 0xF900..0xFAFF || c in 0xFE30..0xFE4F || c in 0xFF00..0xFF60 ||
                c in 0xFFE0..0xFFE6 || c in 0x1F300..0x1F64F || c in 0x1F900..0x1F9FF || c in 0x1F680..0x1F6FF ||
                c in 0x20000..0x2FFFD || c in 0x30000..0x3FFFD -> 2
            else -> 1
        }
        const val TRUECOLOR = 0x1000000
        const val BOLD = 1; const val DIM = 2; const val ITALIC = 4; const val UNDERLINE = 8
        const val BLINK = 16; const val INVERSE = 32; const val HIDDEN = 64; const val STRIKE = 128

        private const val S_GROUND = 0; private const val S_ESC = 1; private const val S_CSI = 2
        private const val S_OSC = 3; private const val S_OSC_ESC = 4; private const val S_CHARSET = 5
        private const val S_HASH = 6; private const val S_DCS = 7; private const val S_DCS_ESC = 8

        // DEC Special Graphics for 0x5F..0x7E
        private const val LINE_DRAWING = " ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"
    }
}
