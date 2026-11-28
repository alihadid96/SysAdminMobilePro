package com.sysadminpro.mobile.feature.vnc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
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
import com.sysadminpro.mobile.proto.vnc.RfbClient
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Renders a VNC framebuffer and translates touch gestures into RFB pointer events:
 * tap = left click, double tap = double click, long press = right click, one-finger drag = move
 * (or drag with the left button held in drag mode), two-finger move = scroll wheel, pinch = zoom/pan.
 */
@SuppressLint("ViewConstructor")
class VncView(context: Context) : View(context) {
    var session: VncSession? = null
        set(v) { field = v; resetView(); invalidate() }
    var scaleMode = "fit" // fit | fill | 1:1
        set(v) { field = v; resetView() }
    var viewOnly = false
    /** When true, one-finger drag holds the left button (select text, move windows). */
    var dragMode = false
    var ctrlSticky = false
    var altSticky = false
    var superSticky = false
    var onStickyConsumed: () -> Unit = {}

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 34, 211, 238); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val m = Matrix()
    private var zoom = 1f
    private var tx = 0f
    private var ty = 0f
    private var px = 0
    private var py = 0
    private var buttons = 0
    private var scrollAcc = 0f
    private var twoFinger = false
    private var lastTwoY = 0f

    init { isFocusable = true; isFocusableInTouchMode = true; setBackgroundColor(Color.BLACK) }

    private fun client(): RfbClient? = session?.client

    private fun baseScale(): Float {
        val c = client() ?: return 1f
        if (c.width == 0 || c.height == 0 || width == 0) return 1f
        val sx = width.toFloat() / c.width; val sy = height.toFloat() / c.height
        return when (scaleMode) { "fill" -> max(sx, sy); "1:1" -> 1f; else -> min(sx, sy) }
    }

    fun resetView() { zoom = 1f; tx = 0f; ty = 0f; clampPan(); invalidate() }

    private fun scale() = baseScale() * zoom

    private fun clampPan() {
        val c = client() ?: return
        val s = scale()
        val cw = c.width * s; val ch = c.height * s
        tx = if (cw <= width) (width - cw) / 2 else tx.coerceIn(width - cw, 0f)
        ty = if (ch <= height) (height - ch) / 2 else ty.coerceIn(height - ch, 0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); clampPan() }

    override fun onDraw(canvas: Canvas) {
        val s = session ?: return
        val bmp = s.bitmap ?: return
        clampPan()
        val sc = scale()
        m.reset(); m.postScale(sc, sc); m.postTranslate(tx, ty)
        paint.isFilterBitmap = sc < 1.5f
        canvas.drawBitmap(bmp, m, paint)
        // pointer marker
        val cx = tx + px * sc; val cy = ty + py * sc
        canvas.drawCircle(cx, cy, 10f, cursorPaint)
    }

    private fun toRemote(x: Float, y: Float): Pair<Int, Int> {
        val c = client() ?: return 0 to 0
        val sc = scale()
        return ((x - tx) / sc).toInt().coerceIn(0, max(0, c.width - 1)) to ((y - ty) / sc).toInt().coerceIn(0, max(0, c.height - 1))
    }

    private fun pointer(mask: Int) { if (!viewOnly) client()?.pointer(mask, px, py) }

    private fun click(button: Int, times: Int = 1) {
        repeat(times) { pointer(buttons or button); pointer(buttons) }
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            moveTo(e.x, e.y); click(1); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { moveTo(e.x, e.y); click(1, 2); return true }
        override fun onLongPress(e: MotionEvent) { moveTo(e.x, e.y); click(4); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (twoFinger || scaler.isInProgress) return true
            if (dragMode && buttons and 1 == 0) { moveTo(e1?.x ?: e2.x, e1?.y ?: e2.y); buttons = buttons or 1; pointer(buttons) }
            moveTo(e2.x, e2.y)
            autoPan(e2.x, e2.y)
            return true
        }
    })

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var fx = 0f; private var fy = 0f
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { fx = d.focusX; fy = d.focusY; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val old = scale()
            zoom = (zoom * d.scaleFactor).coerceIn(1f, 6f)
            val ns = scale()
            // keep the focus point stable and follow finger movement (pan)
            tx = d.focusX - (fx - tx) * (ns / old)
            ty = d.focusY - (fy - ty) * (ns / old)
            fx = d.focusX; fy = d.focusY
            clampPan(); invalidate(); return true
        }
    })

    private fun moveTo(x: Float, y: Float) {
        val (rx, ry) = toRemote(x, y)
        px = rx; py = ry
        pointer(buttons)
        invalidate()
    }

    private fun autoPan(x: Float, y: Float) {
        val edge = 48f
        var changed = false
        if (x < edge) { tx += 20; changed = true } else if (x > width - edge) { tx -= 20; changed = true }
        if (y < edge) { ty += 20; changed = true } else if (y > height - edge) { ty -= 20; changed = true }
        if (changed) { clampPan(); invalidate() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) { twoFinger = true; lastTwoY = (e.getY(0) + e.getY(1)) / 2; scrollAcc = 0f }
            MotionEvent.ACTION_MOVE -> if (twoFinger && e.pointerCount >= 2 && !scaler.isInProgress) {
                val yNow = (e.getY(0) + e.getY(1)) / 2
                scrollAcc += yNow - lastTwoY; lastTwoY = yNow
                val step = 40f * resources.displayMetrics.density
                while (abs(scrollAcc) >= step) {
                    val wheel = if (scrollAcc > 0) 8 else 16 // finger down → content up → wheel up (button 4 = mask 8)
                    click(wheel)
                    scrollAcc -= if (scrollAcc > 0) step else -step
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                twoFinger = false
                if (buttons != 0) { buttons = 0; pointer(0) }
            }
        }
        if (!twoFinger) gestures.onTouchEvent(e)
        return true
    }

    // ---------------- keyboard

    fun showKeyboard() {
        requestFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                text.codePoints().forEach { typeKeysym(RfbClient.keysymForChar(it)) }; return true
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(max(1, beforeLength)) { typeKeysym(0xFF08) }; return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) onKeyDown(event.keyCode, event)
                return true
            }
        }
    }

    /** Presses and releases [keysym], wrapped in any sticky or held modifiers. */
    fun typeKeysym(keysym: Int, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false) {
        val c = client() ?: return
        if (viewOnly) return
        val mods = buildList {
            if (ctrl || ctrlSticky) add(0xFFE3)
            if (alt || altSticky) add(0xFFE9)
            if (superSticky) add(0xFFEB)
            if (shift) add(0xFFE1)
        }
        mods.forEach { c.key(true, it) }
        c.key(true, keysym); c.key(false, keysym)
        mods.reversed().forEach { c.key(false, it) }
        if (ctrlSticky || altSticky || superSticky) { ctrlSticky = false; altSticky = false; superSticky = false; onStickyConsumed() }
    }

    fun sendCtrlAltDel() {
        val c = client() ?: return
        listOf(0xFFE3, 0xFFE9, 0xFFFF).forEach { c.key(true, it) }
        listOf(0xFFFF, 0xFFE9, 0xFFE3).forEach { c.key(false, it) }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val sym = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 0xFF0D
            KeyEvent.KEYCODE_DEL -> 0xFF08
            KeyEvent.KEYCODE_FORWARD_DEL -> 0xFFFF
            KeyEvent.KEYCODE_TAB -> 0xFF09
            KeyEvent.KEYCODE_ESCAPE -> 0xFF1B
            KeyEvent.KEYCODE_DPAD_LEFT -> 0xFF51
            KeyEvent.KEYCODE_DPAD_UP -> 0xFF52
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0xFF53
            KeyEvent.KEYCODE_DPAD_DOWN -> 0xFF54
            KeyEvent.KEYCODE_PAGE_UP -> 0xFF55
            KeyEvent.KEYCODE_PAGE_DOWN -> 0xFF56
            KeyEvent.KEYCODE_MOVE_HOME -> 0xFF50
            KeyEvent.KEYCODE_MOVE_END -> 0xFF57
            KeyEvent.KEYCODE_INSERT -> 0xFF63
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 0xFFBE + (keyCode - KeyEvent.KEYCODE_F1)
            KeyEvent.KEYCODE_BACK -> return super.onKeyDown(keyCode, event)
            else -> null
        }
        if (sym != null) { typeKeysym(sym, event.isCtrlPressed, event.isAltPressed, event.isShiftPressed); return true }
        val uc = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
        if (uc == 0) return super.onKeyDown(keyCode, event)
        typeKeysym(RfbClient.keysymForChar(uc), event.isCtrlPressed, event.isAltPressed)
        return true
    }
}
