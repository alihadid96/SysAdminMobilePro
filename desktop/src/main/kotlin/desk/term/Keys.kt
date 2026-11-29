package desk.term

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import java.awt.event.KeyEvent as AwtKey

/**
 * Key event in AWT terms (id, VK code, char, modifiers). Built from the AWT event when the toolkit exposes it,
 * otherwise from Compose's portable key API (newer Compose versions no longer expose the AWT event).
 */
class Kb(
    val id: Int, val keyCode: Int, val keyChar: Char,
    val isShiftDown: Boolean, val isControlDown: Boolean, val isAltDown: Boolean, val isAltGraphDown: Boolean, val keyLocation: Int,
) {
    val printable: Boolean get() = keyChar != AwtKey.CHAR_UNDEFINED && keyChar.code >= 0x20 && keyChar.code != 0x7F
}

fun KeyEvent.kb(): Kb {
    (nativeKeyEvent as? AwtKey)?.let { e ->
        return Kb(e.id, e.keyCode, e.keyChar, e.isShiftDown, e.isControlDown, e.isAltDown, e.isAltGraphDown, e.keyLocation)
    }
    val id = when (type) { KeyEventType.KeyDown -> AwtKey.KEY_PRESSED; KeyEventType.KeyUp -> AwtKey.KEY_RELEASED; else -> AwtKey.KEY_TYPED }
    val cp = utf16CodePoint
    val ch = if (cp in 1..0xFFFE) cp.toChar() else AwtKey.CHAR_UNDEFINED
    val loc = if (key == Key.ShiftRight || key == Key.CtrlRight || key == Key.AltRight) AwtKey.KEY_LOCATION_RIGHT else AwtKey.KEY_LOCATION_STANDARD
    return Kb(id, key.nativeKeyCode, ch, isShiftPressed, isCtrlPressed, isAltPressed, false, loc)
}
