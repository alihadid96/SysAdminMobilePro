package com.sysadminpro.mobile.feature.terminal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import kotlin.math.max
import kotlin.math.roundToInt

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

@SuppressLint("ViewConstructor")
class TerminalView(context: Context) : View(context) {
    var emulator: TerminalEmulator? = null
        set(v) { field = v; scrollOffset = 0; post { recalcSize() }; invalidate() }
    var client: TerminalClient? = null
    var palette: TermPalette = TermThemes.all[0]
        set(v) { field = v; invalidate() }
    var ctrlSticky = false
    var altSticky = false
    var onStickyConsumed: () -> Unit = {}
    var onFontSizeChanged: (Int) -> Unit = {}
    var onInputLine: (String) -> Unit = {}
    /** Called when a long-press text selection starts (true) or is cleared (false). */
    var onSelectionChanged: (Boolean) -> Unit = {}

    // Selection in visible-cell coordinates at [selOffset] scroll position.
    private var selActive = false
    private var selDragging = false
    private var selR1 = 0; private var selC1 = 0; private var selR2 = 0; private var selC2 = 0
    private var selOffset = 0
    private val selPaint = Paint().apply { color = 0x6622D3EE }
    val hasSelection get() = selActive

    private val lineBuffer = StringBuilder()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val bgPaint = Paint()
    private var charW = 1f
    private var charH = 1f
    private var ascent = 0f
    private var scrollOffset = 0
    private var scrollAccum = 0f
    var fontSizeSp: Int = 14
        set(v) { field = v.coerceIn(7, 32); applyFont(); recalcSize() }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        applyFont()
    }

    private fun applyFont() {
        paint.textSize = fontSizeSp * resources.displayMetrics.scaledDensity
        charW = paint.measureText("M")
        val fm = paint.fontMetrics
        charH = (fm.descent - fm.ascent).let { kotlin.math.ceil(it.toDouble()).toFloat() }
        ascent = -fm.ascent
        invalidate()
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (selActive) { clearSelection(); return true }
            val emu = emulator
            if (emu != null && emu.mouseTracking != 0 && scrollOffset == 0) {
                val (r, c) = cellAt(e.x, e.y)
                emu.encodeMouse(0, c, r, true)?.let { write(it) }
                emu.encodeMouse(0, c, r, false)?.let { write(it) }
                return true
            }
            showKeyboard(); return true
        }
        override fun onLongPress(e: MotionEvent) {
            val (r, c) = cellAt(e.x, e.y)
            selR1 = r; selC1 = c; selR2 = r; selC2 = c; selOffset = scrollOffset
            // expand to the word under the finger
            emulator?.let { emu ->
                val row = emu.rowAt(r, scrollOffset)
                fun isWord(x: Int) = x in row.ch.indices && row.ch[x] != 32 && row.ch[x] != TerminalEmulator.WIDE_TAIL
                if (isWord(c)) { var a = c; var b = c; while (isWord(a - 1)) a--; while (isWord(b + 1)) b++; selC1 = a; selC2 = b }
            }
            selActive = true; selDragging = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onSelectionChanged(true); invalidate()
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val emu = emulator ?: return false
            if (selDragging) return true
            if (emu.mouseTracking != 0 && emu.isAltScreen) {
                scrollAccum += dy
                val (r, c) = cellAt(e2.x, e2.y)
                while (scrollAccum > charH) { emu.encodeMouse(65, c, r, true)?.let { write(it) }; scrollAccum -= charH }
                while (scrollAccum < -charH) { emu.encodeMouse(64, c, r, true)?.let { write(it) }; scrollAccum += charH }
                return true
            }
            if (emu.isAltScreen) {
                // Forward as arrow keys for full-screen apps (less, vim)
                scrollAccum += dy
                while (scrollAccum > charH) { sendKey(if (emu.appCursorKeys) "\u001bOB" else "\u001b[B"); scrollAccum -= charH }
                while (scrollAccum < -charH) { sendKey(if (emu.appCursorKeys) "\u001bOA" else "\u001b[A"); scrollAccum += charH }
                return true
            }
            scrollAccum -= dy
            val lines = (scrollAccum / charH).toInt()
            if (lines != 0) {
                scrollAccum -= lines * charH
                scrollOffset = (scrollOffset + lines).coerceIn(0, emu.scrollback.size)
                invalidate()
            }
            return true
        }
    })

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var acc = 1f
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { acc = 1f; return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            acc *= detector.scaleFactor
            if (acc > 1.15f) { fontSizeSp += 1; acc = 1f; onFontSizeChanged(fontSizeSp) }
            else if (acc < 0.87f) { fontSizeSp -= 1; acc = 1f; onFontSizeChanged(fontSizeSp) }
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selDragging) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> { val (r, c) = cellAt(event.x, event.y); selR2 = r; selC2 = c; invalidate(); return true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { selDragging = false; gestures.onTouchEvent(event); return true }
            }
        }
        scaler.onTouchEvent(event)
        if (!scaler.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    fun showKeyboard() {
        requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun scrollToBottom() { scrollOffset = 0; invalidate() }

    private fun cellAt(x: Float, y: Float): Pair<Int, Int> {
        val emu = emulator ?: return 0 to 0
        return (y / charH).toInt().coerceIn(0, emu.rows - 1) to (x / charW).toInt().coerceIn(0, emu.cols - 1)
    }

    fun selectedText(): String {
        val emu = emulator ?: return ""
        if (!selActive) return ""
        return emu.textRange(selR1, selC1, selR2, selC2, selOffset)
    }

    fun selectAll() {
        val emu = emulator ?: return
        selR1 = 0; selC1 = 0; selR2 = emu.rows - 1; selC2 = emu.cols - 1; selOffset = scrollOffset
        selActive = true; selDragging = false; onSelectionChanged(true); invalidate()
    }

    fun clearSelection() {
        if (!selActive) return
        selActive = false; selDragging = false; onSelectionChanged(false); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recalcSize()
    }

    private fun recalcSize() {
        if (width == 0 || height == 0) return
        val cols = max(10, (width / charW).toInt())
        val rows = max(4, (height / charH).toInt())
        val emu = emulator ?: return
        if (cols != emu.cols || rows != emu.rows) {
            emu.resize(cols, rows)
            client?.resize(cols, rows)
        }
        invalidate()
    }

    fun forceResizeNotify() {
        val emu = emulator ?: return
        client?.resize(emu.cols, emu.rows)
    }

    private fun resolve(color: Int, isFg: Boolean, bold: Boolean): Int {
        val p = palette
        return when {
            color == TerminalEmulator.DEFAULT -> if (isFg) p.fg else p.bg
            color and TerminalEmulator.TRUECOLOR != 0 -> (0xFF shl 24) or (color and 0xFFFFFF)
            isFg && bold && color < 8 -> TermThemes.color256(color + 8, p)
            else -> TermThemes.color256(color, p)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.bg)
        val emu = emulator ?: return
        synchronized(emu) {
            val rows = emu.rows
            val cols = emu.cols
            val sb = StringBuilder()
            for (y in 0 until rows) {
                val row = emu.rowAt(y, scrollOffset)
                val top = y * charH
                var x = 0
                val n = minOf(cols, row.ch.size)
                while (x < n) {
                    val at = row.at[x]
                    var fg = resolve(row.fg[x], true, at and TerminalEmulator.BOLD != 0)
                    var bg = resolve(row.bg[x], false, false)
                    if (at and TerminalEmulator.INVERSE != 0) { val t = fg; fg = bg; bg = t }
                    // run of identical style
                    var end = x + 1
                    while (end < n && row.at[end] == at && row.fg[end] == row.fg[x] && row.bg[end] == row.bg[x]) end++
                    if (bg != palette.bg) {
                        bgPaint.color = bg
                        canvas.drawRect(x * charW, top, end * charW, top + charH, bgPaint)
                    }
                    if (at and TerminalEmulator.HIDDEN == 0) {
                        sb.setLength(0)
                        for (i in x until end) sb.appendCodePoint(row.ch[i])
                        val text = sb.toString()
                        if (text.isNotBlank()) {
                            paint.color = if (at and TerminalEmulator.DIM != 0) (fg and 0x00FFFFFF) or (0xAA shl 24) else fg
                            paint.isFakeBoldText = at and TerminalEmulator.BOLD != 0
                            paint.textSkewX = if (at and TerminalEmulator.ITALIC != 0) -0.2f else 0f
                            paint.isUnderlineText = at and TerminalEmulator.UNDERLINE != 0
                            paint.isStrikeThruText = at and TerminalEmulator.STRIKE != 0
                            // draw char by char on the grid to keep alignment for wide glyphs
                            var cx = x
                            var i = 0
                            while (i < text.length) {
                                val cp = text.codePointAt(i)
                                val len = Character.charCount(cp)
                                if (cp != 32 && cp != TerminalEmulator.WIDE_TAIL) canvas.drawText(text, i, i + len, cx * charW, top + ascent, paint)
                                i += len; cx++
                            }
                        }
                    }
                    x = end
                }
            }
            if (selActive) {
                val (a, b) = if (selR1 < selR2 || (selR1 == selR2 && selC1 <= selC2)) (selR1 to selC1) to (selR2 to selC2) else (selR2 to selC2) to (selR1 to selC1)
                val shift = scrollOffset - selOffset
                for (r in a.first..b.first) {
                    val y = r + shift
                    if (y !in 0 until rows) continue
                    val from = if (r == a.first) a.second else 0
                    val to = if (r == b.first) b.second else cols - 1
                    canvas.drawRect(from * charW, y * charH, (to + 1) * charW, (y + 1) * charH, selPaint)
                }
            }
            if (scrollOffset == 0 && emu.cursorVisible) {
                bgPaint.color = (palette.cursor and 0x00FFFFFF) or (0x99 shl 24)
                val cx = emu.cursorX * charW
                val cy = emu.cursorY * charH
                if (hasFocus()) canvas.drawRect(cx, cy, cx + charW, cy + charH, bgPaint)
                else { bgPaint.style = Paint.Style.STROKE; canvas.drawRect(cx, cy, cx + charW, cy + charH, bgPaint); bgPaint.style = Paint.Style.FILL }
            }
            if (scrollOffset > 0) {
                paint.color = palette.cursor; paint.isFakeBoldText = false; paint.isUnderlineText = false; paint.textSkewX = 0f
                val label = "↑ $scrollOffset"
                canvas.drawText(label, width - paint.measureText(label) - 8, ascent + 4, paint)
            }
        }
    }

    // ---------- Input ----------

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                sendText(text.toString()); return true
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(max(1, beforeLength)) { sendKey("\u007f") }; return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) onKeyDown(event.keyCode, event)
                return true
            }
            override fun performEditorAction(actionCode: Int): Boolean { sendKey("\r"); return true }
        }
    }

    fun sendText(s: String) {
        if (s.isEmpty()) return
        val out = StringBuilder()
        for (ch in s) {
            when {
                ch == '\n' -> { out.append('\r'); flushLine() }
                ctrlSticky && ch.isLetter() -> { out.append((ch.lowercaseChar().code and 0x1F).toChar()); consumeSticky() }
                ctrlSticky && ch in "@[\\]^_ " -> { out.append(if (ch == ' ') 0.toChar() else (ch.code and 0x1F).toChar()); consumeSticky() }
                altSticky -> { out.append('\u001b').append(ch); consumeSticky() }
                else -> { out.append(ch); lineBuffer.append(ch) }
            }
        }
        write(out.toString())
    }

    private fun flushLine() {
        val line = lineBuffer.toString().trim()
        if (line.isNotEmpty()) onInputLine(line)
        lineBuffer.setLength(0)
    }

    private fun consumeSticky() { ctrlSticky = false; altSticky = false; onStickyConsumed() }

    fun sendKey(seq: String) {
        when (seq) {
            "\r" -> flushLine()
            "\u007f" -> if (lineBuffer.isNotEmpty()) lineBuffer.setLength(lineBuffer.length - 1)
            "\u0003", "\u0015" -> lineBuffer.setLength(0)
        }
        write(seq)
    }

    fun paste(text: String) {
        val emu = emulator
        val clean = text.replace("\r\n", "\r").replace('\n', '\r')
        if (emu?.bracketedPaste == true) write("\u001b[200~$clean\u001b[201~") else write(clean)
    }

    private fun write(s: String) {
        if (selActive && !selDragging) clearSelection()
        scrollToBottom()
        client?.write(s.toByteArray(Charsets.UTF_8))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val emu = emulator
        val app = emu?.appCursorKeys == true
        val mod = modifierParam(event)
        fun cursor(c: Char) = if (mod > 1) "\u001b[1;$mod$c" else if (app) "\u001bO$c" else "\u001b[$c"
        fun tilde(n: Int) = if (mod > 1) "\u001b[$n;$mod~" else "\u001b[$n~"
        val seq: String? = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> if (event.isAltPressed) "\u001b\u007f" else "\u007f"
            KeyEvent.KEYCODE_FORWARD_DEL -> tilde(3)
            KeyEvent.KEYCODE_TAB -> if (event.isShiftPressed) "\u001b[Z" else "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            KeyEvent.KEYCODE_DPAD_UP -> cursor('A')
            KeyEvent.KEYCODE_DPAD_DOWN -> cursor('B')
            KeyEvent.KEYCODE_DPAD_RIGHT -> cursor('C')
            KeyEvent.KEYCODE_DPAD_LEFT -> cursor('D')
            KeyEvent.KEYCODE_MOVE_HOME -> if (mod > 1) "\u001b[1;${mod}H" else if (app) "\u001bOH" else "\u001b[H"
            KeyEvent.KEYCODE_MOVE_END -> if (mod > 1) "\u001b[1;${mod}F" else if (app) "\u001bOF" else "\u001b[F"
            KeyEvent.KEYCODE_PAGE_UP -> tilde(5)
            KeyEvent.KEYCODE_PAGE_DOWN -> tilde(6)
            KeyEvent.KEYCODE_INSERT -> tilde(2)
            KeyEvent.KEYCODE_F1 -> if (mod > 1) "\u001b[1;${mod}P" else "\u001bOP"
            KeyEvent.KEYCODE_F2 -> if (mod > 1) "\u001b[1;${mod}Q" else "\u001bOQ"
            KeyEvent.KEYCODE_F3 -> if (mod > 1) "\u001b[1;${mod}R" else "\u001bOR"
            KeyEvent.KEYCODE_F4 -> if (mod > 1) "\u001b[1;${mod}S" else "\u001bOS"
            KeyEvent.KEYCODE_F5 -> tilde(15)
            KeyEvent.KEYCODE_F6 -> tilde(17)
            KeyEvent.KEYCODE_F7 -> tilde(18)
            KeyEvent.KEYCODE_F8 -> tilde(19)
            KeyEvent.KEYCODE_F9 -> tilde(20)
            KeyEvent.KEYCODE_F10 -> tilde(21)
            KeyEvent.KEYCODE_F11 -> tilde(23)
            KeyEvent.KEYCODE_F12 -> tilde(24)
            KeyEvent.KEYCODE_BACK -> return super.onKeyDown(keyCode, event)
            else -> null
        }
        if (seq != null) { sendKey(seq); return true }

        val ctrl = event.isCtrlPressed || ctrlSticky
        val alt = event.isAltPressed || altSticky
        val uc = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
        if (uc == 0) return super.onKeyDown(keyCode, event)
        var ch = uc.toChar()
        val sb = StringBuilder()
        if (alt) sb.append('\u001b')
        if (ctrl) {
            ch = when {
                ch.isLetter() -> (ch.lowercaseChar().code and 0x1F).toChar()
                ch == ' ' || ch == '2' || ch == '@' -> 0.toChar()
                ch in "[3" -> '\u001b'
                ch in "\\4" -> '\u001c'
                ch in "]5" -> '\u001d'
                ch in "^6" -> '\u001e'
                ch in "_-7/" -> '\u001f'
                ch == '8' || ch == '?' -> '\u007f'
                else -> ch
            }
        }
        sb.append(ch)
        if (ctrlSticky || altSticky) consumeSticky()
        if (ctrl || alt) write(sb.toString()) else sendText(sb.toString())
        return true
    }

    private fun modifierParam(e: KeyEvent): Int {
        var m = 0
        if (e.isShiftPressed) m = m or 1
        if (e.isAltPressed) m = m or 2
        if (e.isCtrlPressed) m = m or 4
        return if (m == 0) 1 else m + 1
    }

    fun cellSizePx(): Pair<Int, Int> = charW.roundToInt() to charH.roundToInt()
}
