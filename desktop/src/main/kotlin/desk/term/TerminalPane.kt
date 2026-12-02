package desk.term

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.feature.terminal.TermPalette
import com.sysadminpro.mobile.feature.terminal.TermThemes
import com.sysadminpro.mobile.feature.terminal.TerminalClient
import com.sysadminpro.mobile.feature.terminal.TerminalEmulator
import desk.ui.clipboardText
import desk.ui.copyText
import kotlinx.coroutines.flow.MutableStateFlow
import java.awt.event.KeyEvent as AwtKey

/** Selection anchors in absolute rows (0 = first visible row of the live screen, negative = scrollback). */
private data class Sel(val r1: Int, val c1: Int, val r2: Int, val c2: Int)

/**
 * Terminal view for Windows: draws a [TerminalEmulator] on a Compose canvas and sends keyboard, paste and mouse input
 * to the [TerminalClient]. Same rendering rules as the Android TerminalView (256/true colour, bold, dim, italic,
 * underline, strike, inverse, wide glyphs), with mouse selection, wheel scrollback and xterm mouse reporting.
 */
@Composable
fun TerminalPane(
    emu: TerminalEmulator,
    client: TerminalClient,
    updates: MutableStateFlow<Long>,
    fontSize: Int,
    themeName: String,
    modifier: Modifier = Modifier,
    onFontSize: (Int) -> Unit = {},
    onCommand: (String) -> Unit = {},
    focus: FocusRequester = remember { FocusRequester() },
) {
    val palette: TermPalette = remember(themeName) { TermThemes.byName(themeName) }
    val tick by updates.collectAsState()
    val measurer = rememberTextMeasurer(cacheSize = 1024)
    val family = FontFamily.Monospace
    val base = remember(fontSize) { TextStyle(fontFamily = family, fontSize = fontSize.sp) }
    // Measure 10 Ms to get the true per-character advance; measuring a single char includes layout padding that
    // accumulates into a visible gap between the last typed character and the cursor.
    val cell = remember(fontSize) { measurer.measure("MMMMMMMMMM", base).size }
    val cw = (cell.width / 10f).coerceAtLeast(4f)
    val ch = cell.height.toFloat().coerceAtLeast(8f)
    var offset by remember(emu) { mutableStateOf(0) }
    var sel by remember(emu) { mutableStateOf<Sel?>(null) }
    var focused by remember { mutableStateOf(false) }
    var line by remember(emu) { mutableStateOf(StringBuilder()) }
    val sentOnPress = remember(emu) { BooleanArray(1) }
    var viewSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    fun send(s: String) {
        if (s.isEmpty()) return
        offset = 0
        client.write(s.toByteArray(Charsets.UTF_8))
        // naive command capture for history: printable chars until Enter
        for (c in s) when {
            c == '\r' -> { val cmd = line.toString().trim(); if (cmd.isNotEmpty()) onCommand(cmd); line = StringBuilder() }
            c == '\u007f' -> if (line.isNotEmpty()) line.setLength(line.length - 1)
            c.code >= 0x20 && c != '\u001b' -> line.append(c)
            c == '\u0003' || c == '\u0015' -> line = StringBuilder()
        }
    }

    fun paste(text: String) {
        val clean = text.replace("\r\n", "\r").replace('\n', '\r')
        if (emu.bracketedPaste) send("\u001b[200~$clean\u001b[201~") else send(clean)
    }

    fun selectedText(): String? {
        val s = sel ?: return null
        val t = synchronized(emu) { emu.textRange(s.r1 + offset, s.c1, s.r2 + offset, s.c2, offset) }
        return t.ifEmpty { null }
    }

    LaunchedEffect(viewSize, cw, ch) {
        if (viewSize.width <= 0 || viewSize.height <= 0) return@LaunchedEffect
        val cols = (viewSize.width / cw).toInt().coerceIn(10, 500)
        val rows = (viewSize.height / ch).toInt().coerceIn(4, 300)
        if (cols != emu.cols || rows != emu.rows) {
            emu.resize(cols, rows)
            client.resize(emu.cols, emu.rows)
            updates.value++
        }
    }

    Box(modifier) {
        Canvas(
            Modifier.fillMaxSize()
                .onSizeChanged { viewSize = it }
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused }
                .focusable()
                .onPreviewKeyEvent { ev -> handleKey(ev, emu, ::send, ::paste, ::selectedText, { sel = null }, { o -> offset = o(offset).coerceIn(0, maxScroll(emu)) }, fontSize, onFontSize, sentOnPress) }
                .pointerInput(emu, cw, ch) {
                    awaitPointerEventScope {
                        var dragging = false
                        var start: Pair<Int, Int>? = null
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch0 = e.changes.firstOrNull() ?: continue
                            val col = (ch0.position.x / cw).toInt().coerceIn(0, emu.cols - 1)
                            val row = (ch0.position.y / ch).toInt().coerceIn(0, emu.rows - 1)
                            val shift = e.keyboardModifiers.isShiftPressed
                            val reporting = emu.mouseTracking != 0 && !shift
                            when (e.type) {
                                PointerEventType.Press -> {
                                    focus.requestFocus()
                                    val btn = when { e.buttons.isSecondaryPressed -> 2; e.buttons.isTertiaryPressed -> 1; else -> 0 }
                                    if (reporting) { emu.encodeMouse(btn, col, row, true)?.let { send(it) }; continue }
                                    if (btn == 2) {
                                        val t = selectedText()
                                        if (t != null) { copyText(t); sel = null } else clipboardText()?.let { paste(it) }
                                    } else if (btn == 0) {
                                        dragging = true; start = row - offset to col; sel = null
                                    }
                                }
                                PointerEventType.Move -> {
                                    if (reporting && e.buttons.isPrimaryPressed) { emu.encodeMouse(0, col, row, true, motion = true)?.let { send(it) }; continue }
                                    val s = start
                                    if (dragging && s != null) {
                                        val abs = row - offset
                                        if (abs != s.first || col != s.second) sel = Sel(s.first, s.second, abs, col)
                                    }
                                }
                                PointerEventType.Release -> {
                                    if (reporting) { emu.encodeMouse(0, col, row, false)?.let { send(it) }; continue }
                                    if (dragging) {
                                        dragging = false
                                        // Windows Terminal style: selection is copied on release
                                        selectedText()?.let { copyText(it) }
                                    }
                                }
                                PointerEventType.Scroll -> {
                                    val dy = ch0.scrollDelta.y
                                    if (e.keyboardModifiers.isCtrlPressed) { onFontSize((fontSize + if (dy < 0) 1 else -1).coerceIn(8, 32)); ch0.consume(); continue }
                                    val steps = if (dy < 0) -3 else 3
                                    when {
                                        reporting -> repeat(3) { emu.encodeMouse(if (dy < 0) 64 else 65, col, row, true)?.let { send(it) } }
                                        emu.isAltScreen -> repeat(3) { send(if (dy < 0) (if (emu.appCursorKeys) "\u001bOA" else "\u001b[A") else (if (emu.appCursorKeys) "\u001bOB" else "\u001b[B")) }
                                        else -> offset = (offset - steps).coerceIn(0, maxScroll(emu))
                                    }
                                    ch0.consume()
                                }
                                else -> {}
                            }
                        }
                    }
                }
        ) {
            if (tick == Long.MIN_VALUE) return@Canvas
            drawRect(Color(palette.bg))
            synchronized(emu) {
                val rows = emu.rows
                val cols = emu.cols
                val off = offset.coerceIn(0, maxScroll(emu))
                val sb = StringBuilder()
                for (y in 0 until rows) {
                    val r = emu.rowAt(y, off)
                    val top = y * ch
                    if (top >= size.height) break
                    var x = 0
                    val n = minOf(cols, r.ch.size)
                    while (x < n) {
                        val at = r.at[x]
                        var fg = resolve(palette, r.fg[x], true, at and TerminalEmulator.BOLD != 0)
                        var bg = resolve(palette, r.bg[x], false, false)
                        if (at and TerminalEmulator.INVERSE != 0) { val t = fg; fg = bg; bg = t }
                        var end = x + 1
                        while (end < n && r.at[end] == at && r.fg[end] == r.fg[x] && r.bg[end] == r.bg[x]) end++
                        if (bg != palette.bg) drawRect(Color(bg), Offset(x * cw, top), Size((end - x) * cw, ch))
                        if (at and TerminalEmulator.HIDDEN == 0) {
                            val color = if (at and TerminalEmulator.DIM != 0) Color(fg).copy(alpha = 0.66f) else Color(fg)
                            val deco = when {
                                at and TerminalEmulator.UNDERLINE != 0 && at and TerminalEmulator.STRIKE != 0 -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                                at and TerminalEmulator.UNDERLINE != 0 -> TextDecoration.Underline
                                at and TerminalEmulator.STRIKE != 0 -> TextDecoration.LineThrough
                                else -> null
                            }
                            val style = base.copy(color = color,
                                fontWeight = if (at and TerminalEmulator.BOLD != 0) FontWeight.Bold else FontWeight.Normal,
                                fontStyle = if (at and TerminalEmulator.ITALIC != 0) FontStyle.Italic else FontStyle.Normal,
                                textDecoration = deco)
                            // ASCII runs are drawn in one call; other glyphs cell by cell to keep the grid aligned
                            var i = x
                            while (i < end) {
                                val cp = r.ch[i]
                                if (cp in 33..126) {
                                    sb.setLength(0)
                                    val s0 = i
                                    while (i < end && r.ch[i] in 32..126) { sb.append(r.ch[i].toChar()); i++ }
                                    val text = sb.toString().trimEnd()
                                    if (text.isNotEmpty()) drawText(measurer, text, Offset(s0 * cw, top), style, softWrap = false, maxLines = 1,
                                        size = Size((text.length + 1) * cw, ch))
                                } else {
                                    if (cp != 32 && cp != TerminalEmulator.WIDE_TAIL && cp > 0) {
                                        val w = TerminalEmulator.charWidth(cp).coerceAtLeast(1)
                                        drawText(measurer, String(Character.toChars(cp)), Offset(i * cw, top), style, softWrap = false, maxLines = 1,
                                            size = Size(w * cw + cw, ch))
                                    }
                                    i++
                                }
                            }
                        }
                        x = end
                    }
                }
                sel?.let { s ->
                    val forward = s.r1 < s.r2 || (s.r1 == s.r2 && s.c1 <= s.c2)
                    val (ar, ac) = if (forward) s.r1 to s.c1 else s.r2 to s.c2
                    val (br, bc) = if (forward) s.r2 to s.c2 else s.r1 to s.c1
                    for (abs in ar..br) {
                        val y = abs + off
                        if (y !in 0 until rows) continue
                        val from = if (abs == ar) ac else 0
                        val to = if (abs == br) bc else cols - 1
                        drawRect(Color(palette.cursor).copy(alpha = 0.30f), Offset(from * cw, y * ch), Size((to - from + 1) * cw, ch))
                    }
                }
                if (off == 0 && emu.cursorVisible) {
                    val c = Color(palette.cursor).copy(alpha = 0.6f)
                    val o = Offset(emu.cursorX * cw, emu.cursorY * ch)
                    if (focused) drawRect(c, o, Size(cw, ch)) else drawRect(c, o, Size(cw, ch), style = Stroke(1.5f))
                }
                if (off > 0) {
                    val label = "↑ $off"
                    val m = measurer.measure(label, base.copy(color = Color(palette.cursor)))
                    drawText(m, topLeft = Offset(size.width - m.size.width - 10f, 4f))
                }
            }
        }
    }
    LaunchedEffect(emu) { focus.requestFocus() }
}

private fun maxScroll(emu: TerminalEmulator) = if (emu.isAltScreen) 0 else emu.scrollback.size

private fun resolve(p: TermPalette, color: Int, isFg: Boolean, bold: Boolean): Int = when {
    color == TerminalEmulator.DEFAULT -> if (isFg) p.fg else p.bg
    color and TerminalEmulator.TRUECOLOR != 0 -> (0xFF shl 24) or (color and 0xFFFFFF)
    isFg && bold && color < 8 -> TermThemes.color256(color + 8, p)
    else -> TermThemes.color256(color, p)
}

private fun handleKey(
    ev: KeyEvent, emu: TerminalEmulator, send: (String) -> Unit, paste: (String) -> Unit, selected: () -> String?,
    clearSel: () -> Unit, scroll: ((Int) -> Int) -> Unit, fontSize: Int, onFontSize: (Int) -> Unit, sentOnPress: BooleanArray,
): Boolean {
    val ne = ev.kb()
    if (ne.id == AwtKey.KEY_RELEASED) return true
    if (ne.id != AwtKey.KEY_PRESSED) {
        // Typed character: used when the key-down event carried no character (dead keys, IME, some layouts).
        if (sentOnPress[0]) { sentOnPress[0] = false; return true }
        val ctrlOnly = ne.isControlDown && !ne.isAltDown
        if (ne.printable && !ctrlOnly) send(if (ne.isAltDown && !ne.isControlDown) "\u001b${ne.keyChar}" else ne.keyChar.toString())
        return true
    }
    sentOnPress[0] = false
    val shift = ne.isShiftDown; val ctrl = ne.isControlDown; val alt = ne.isAltDown
    val altGr = ne.isAltGraphDown || (ctrl && alt)
    val code = ne.keyCode

    // Window-level shortcuts
    if (ctrl && shift && code == AwtKey.VK_C) { selected()?.let { copyText(it) }; clearSel(); return true }
    if (ctrl && shift && code == AwtKey.VK_V) { clipboardText()?.let(paste); return true }
    if (ctrl && code == AwtKey.VK_INSERT) { selected()?.let { copyText(it) }; return true }
    if (shift && code == AwtKey.VK_INSERT) { clipboardText()?.let(paste); return true }
    if (shift && code == AwtKey.VK_PAGE_UP) { scroll { it + emu.rows - 1 }; return true }
    if (shift && code == AwtKey.VK_PAGE_DOWN) { scroll { it - (emu.rows - 1) }; return true }
    if (ctrl && !alt && (code == AwtKey.VK_EQUALS || code == AwtKey.VK_ADD)) { onFontSize((fontSize + 1).coerceAtMost(32)); return true }
    if (ctrl && !alt && (code == AwtKey.VK_MINUS || code == AwtKey.VK_SUBTRACT)) { onFontSize((fontSize - 1).coerceAtLeast(8)); return true }
    if (ctrl && !alt && code == AwtKey.VK_0) { onFontSize(14); return true }

    var m = 0
    if (shift) m = m or 1
    if (alt && !altGr) m = m or 2
    if (ctrl && !altGr) m = m or 4
    val mod = if (m == 0) 1 else m + 1
    val app = emu.appCursorKeys
    fun cursor(c: Char) = if (mod > 1) "\u001b[1;$mod$c" else if (app) "\u001bO$c" else "\u001b[$c"
    fun tilde(n: Int) = if (mod > 1) "\u001b[$n;$mod~" else "\u001b[$n~"
    fun ss3(c: Char) = if (mod > 1) "\u001b[1;$mod$c" else "\u001bO$c"
    val seq: String? = when (code) {
        AwtKey.VK_ENTER -> if (alt && !altGr) "\u001b\r" else "\r"
        AwtKey.VK_BACK_SPACE -> if (ctrl && !altGr) "\u0008" else if (alt && !altGr) "\u001b\u007f" else "\u007f"
        AwtKey.VK_DELETE -> tilde(3)
        AwtKey.VK_TAB -> if (shift) "\u001b[Z" else "\t"
        AwtKey.VK_ESCAPE -> "\u001b"
        AwtKey.VK_UP -> cursor('A')
        AwtKey.VK_DOWN -> cursor('B')
        AwtKey.VK_RIGHT -> cursor('C')
        AwtKey.VK_LEFT -> cursor('D')
        AwtKey.VK_HOME -> if (mod > 1) "\u001b[1;${mod}H" else if (app) "\u001bOH" else "\u001b[H"
        AwtKey.VK_END -> if (mod > 1) "\u001b[1;${mod}F" else if (app) "\u001bOF" else "\u001b[F"
        AwtKey.VK_PAGE_UP -> tilde(5)
        AwtKey.VK_PAGE_DOWN -> tilde(6)
        AwtKey.VK_INSERT -> tilde(2)
        AwtKey.VK_F1 -> ss3('P'); AwtKey.VK_F2 -> ss3('Q'); AwtKey.VK_F3 -> ss3('R'); AwtKey.VK_F4 -> ss3('S')
        AwtKey.VK_F5 -> tilde(15); AwtKey.VK_F6 -> tilde(17); AwtKey.VK_F7 -> tilde(18); AwtKey.VK_F8 -> tilde(19)
        AwtKey.VK_F9 -> tilde(20); AwtKey.VK_F10 -> tilde(21); AwtKey.VK_F11 -> tilde(23); AwtKey.VK_F12 -> tilde(24)
        else -> null
    }
    if (seq != null) { send(seq); return true }

    if (ctrl && !altGr) {
        val c: Char? = when {
            code in AwtKey.VK_A..AwtKey.VK_Z -> (code - AwtKey.VK_A + 1).toChar()
            code == AwtKey.VK_SPACE || code == AwtKey.VK_2 || code == AwtKey.VK_AT -> 0.toChar()
            code == AwtKey.VK_OPEN_BRACKET || code == AwtKey.VK_3 -> '\u001b'
            code == AwtKey.VK_BACK_SLASH || code == AwtKey.VK_4 -> '\u001c'
            code == AwtKey.VK_CLOSE_BRACKET || code == AwtKey.VK_5 -> '\u001d'
            code == AwtKey.VK_6 -> '\u001e'
            code == AwtKey.VK_7 || code == AwtKey.VK_SLASH -> '\u001f'
            code == AwtKey.VK_8 -> '\u007f'
            else -> null
        }
        if (c != null) { send((if (alt) "\u001b" else "") + c); return true }
        return true
    }
    val k = ne.keyChar
    if (!ne.printable) return false
    send(if (alt && !altGr) "\u001b$k" else k.toString())
    sentOnPress[0] = true
    return true
}
