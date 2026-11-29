package desk.vnc

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.sysadminpro.mobile.proto.vnc.RfbClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import desk.term.kb
import java.awt.event.KeyEvent as AwtKey

/** Converts the RFB framebuffer (ARGB ints) to an image. */
private fun frameImage(c: RfbClient): ImageBitmap? {
    val w = c.width; val h = c.height
    val px = c.pixels
    if (w <= 0 || h <= 0 || px.size < w * h) return null
    val bytes = ByteArray(w * h * 4)
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(px, 0, w * h)
    return Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bytes, w * 4).toComposeImageBitmap()
}

/** Remote screen: scaled framebuffer with mouse, wheel and keyboard forwarding. */
@Composable
fun VncPane(s: VncSession, scale: String, viewOnly: Boolean, modifier: Modifier = Modifier, focus: FocusRequester = remember { FocusRequester() }) {
    val frame by s.frame.collectAsState()
    var image by remember(s) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(s, frame) {
        val c = s.client ?: return@LaunchedEffect
        image = withContext(Dispatchers.Default) { frameImage(c) } ?: image
    }
    var dst by remember { mutableStateOf(Triple(0f, 0f, 1f)) } // x, y, scale
    var mask by remember { mutableStateOf(0) }
    val pressed = remember { HashMap<Int, Int>() }

    fun toFb(p: Offset): Pair<Int, Int>? {
        val c = s.client ?: return null
        val (ox, oy, k) = dst
        val x = ((p.x - ox) / k).toInt(); val y = ((p.y - oy) / k).toInt()
        if (x < 0 || y < 0 || x >= c.width || y >= c.height) return null
        return x to y
    }

    Box(modifier) {
        Canvas(
            Modifier.fillMaxSize()
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { ev -> if (viewOnly) false else sendKey(ev, s, pressed) }
                .pointerInput(s, viewOnly) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull() ?: continue
                            if (e.type == PointerEventType.Press) focus.requestFocus()
                            if (viewOnly) continue
                            val c = s.client ?: continue
                            val pos = toFb(ch.position) ?: continue
                            when (e.type) {
                                PointerEventType.Press, PointerEventType.Release, PointerEventType.Move -> {
                                    var m = 0
                                    if (e.buttons.isPrimaryPressed) m = m or 1
                                    if (e.buttons.isTertiaryPressed) m = m or 2
                                    if (e.buttons.isSecondaryPressed) m = m or 4
                                    c.pointer(m, pos.first, pos.second)
                                    mask = m
                                }
                                PointerEventType.Scroll -> {
                                    val bit = if (ch.scrollDelta.y < 0) 8 else 16
                                    c.pointer(mask or bit, pos.first, pos.second); c.pointer(mask, pos.first, pos.second)
                                    ch.consume()
                                }
                                else -> {}
                            }
                        }
                    }
                }
        ) {
            drawRect(Color(0xFF05080F))
            val img = image ?: return@Canvas
            val iw = img.width.toFloat(); val ih = img.height.toFloat()
            val k = when (scale) {
                "1:1" -> 1f
                "fill" -> maxOf(size.width / iw, size.height / ih)
                else -> minOf(size.width / iw, size.height / ih)
            }
            val w = iw * k; val h = ih * k
            val ox = if (scale == "1:1") 0f else (size.width - w) / 2f
            val oy = if (scale == "1:1") 0f else (size.height - h) / 2f
            if (dst.first != ox || dst.second != oy || dst.third != k) dst = Triple(ox, oy, k)
            drawImage(img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
                dstOffset = IntOffset(ox.toInt(), oy.toInt()), dstSize = IntSize(w.toInt(), h.toInt()),
                filterQuality = if (k < 1f) FilterQuality.Medium else FilterQuality.Low)
        }
    }
    LaunchedEffect(s) { focus.requestFocus() }
}

private fun sendKey(ev: KeyEvent, s: VncSession, pressed: HashMap<Int, Int>): Boolean {
    val ne = ev.kb()
    val c = s.client ?: return true
    when (ne.id) {
        AwtKey.KEY_PRESSED -> {
            val sym = keysym(ne) ?: return true
            pressed[ne.keyCode] = sym
            c.key(true, sym)
        }
        AwtKey.KEY_RELEASED -> {
            val sym = pressed.remove(ne.keyCode) ?: keysym(ne) ?: return true
            c.key(false, sym)
        }
    }
    return true
}

/** AWT key → X11 keysym. */
fun keysym(e: desk.term.Kb): Int? {
    val special = when (e.keyCode) {
        AwtKey.VK_BACK_SPACE -> 0xFF08; AwtKey.VK_TAB -> 0xFF09; AwtKey.VK_ENTER -> 0xFF0D; AwtKey.VK_ESCAPE -> 0xFF1B
        AwtKey.VK_INSERT -> 0xFF63; AwtKey.VK_DELETE -> 0xFFFF; AwtKey.VK_HOME -> 0xFF50; AwtKey.VK_END -> 0xFF57
        AwtKey.VK_PAGE_UP -> 0xFF55; AwtKey.VK_PAGE_DOWN -> 0xFF56
        AwtKey.VK_LEFT -> 0xFF51; AwtKey.VK_UP -> 0xFF52; AwtKey.VK_RIGHT -> 0xFF53; AwtKey.VK_DOWN -> 0xFF54
        AwtKey.VK_SHIFT -> if (e.keyLocation == AwtKey.KEY_LOCATION_RIGHT) 0xFFE2 else 0xFFE1
        AwtKey.VK_CONTROL -> if (e.keyLocation == AwtKey.KEY_LOCATION_RIGHT) 0xFFE4 else 0xFFE3
        AwtKey.VK_ALT -> 0xFFE9; AwtKey.VK_ALT_GRAPH -> 0xFE03
        AwtKey.VK_WINDOWS, AwtKey.VK_META -> 0xFFEB
        AwtKey.VK_CONTEXT_MENU -> 0xFF67
        AwtKey.VK_CAPS_LOCK -> 0xFFE5; AwtKey.VK_NUM_LOCK -> 0xFF7F; AwtKey.VK_SCROLL_LOCK -> 0xFF14
        AwtKey.VK_PRINTSCREEN -> 0xFF61; AwtKey.VK_PAUSE -> 0xFF13
        in AwtKey.VK_F1..AwtKey.VK_F12 -> 0xFFBE + (e.keyCode - AwtKey.VK_F1)
        else -> null
    }
    if (special != null) return special
    val code = e.keyCode
    // With Ctrl held the AWT char is a control code: send the base key instead.
    if ((e.isControlDown && !e.isAltGraphDown) || !e.printable) {
        if (code in AwtKey.VK_A..AwtKey.VK_Z) return ('a'.code + (code - AwtKey.VK_A)) + if (e.isShiftDown) -32 else 0
        if (code in AwtKey.VK_0..AwtKey.VK_9) return '0'.code + (code - AwtKey.VK_0)
    }
    val k = e.keyChar
    if (k != AwtKey.CHAR_UNDEFINED && k.code >= 0x20 && k.code != 0x7F) return RfbClient.keysymForChar(k.code)
    if (code == AwtKey.VK_SPACE) return 0x20
    return null
}

/** Sends Ctrl+Alt+Del to the remote desktop. */
fun sendCtrlAltDel(s: VncSession) {
    val c = s.client ?: return
    listOf(0xFFE3, 0xFFE9, 0xFFFF).forEach { c.key(true, it) }
    listOf(0xFFFF, 0xFFE9, 0xFFE3).forEach { c.key(false, it) }
}
