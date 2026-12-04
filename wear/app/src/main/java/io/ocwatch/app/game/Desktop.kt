package io.ocwatch.app.game

import android.view.MotionEvent
import android.view.View
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.input.MouseButtonPacket
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The PC's whole desktop on the round screen, operated from the watch. The view is zoomed and moved on the watch
 * itself (no round trip): the bezel zooms around the dial's middle, two fingers move it, a
 * pinch zooms around the fingers. The pointer is the watch's own, in desktop coordinates, sent as absolute positions,
 * so the watch always knows where it is (the zoom follows it): a paired mouse moves it, a finger puts it where it
 * touches (tap = click, long press = right click, drag = drag).
 */
class Desktop(private val conn: NvConnection, private val streamW: Int, private val streamH: Int) {
    /** The picture's base size on screen (fitted), and the screen's centre. Set by the activity's layout. */
    var baseW = 1f; var baseH = 1f; var cx = 0f; var cy = 0f
    var zoom = 1f; private set
    private var tx = 0f; private var ty = 0f
    /** The pointer, 0..1 across the desktop. */
    var u = 0.5f; private set
    var v = 0.5f; private set
    var onChange: () -> Unit = {}
    /** Counts every move of the pointer or the view (and every button change): what draws the pointer ring reads it,
     *  so the ring follows without the screen around it being composed again. */
    val moves = androidx.compose.runtime.mutableIntStateOf(0)
    /** A mouse has been used on this stream (the pointer ring shows from then on, whatever the device list says). */
    val mouseSeen = androidx.compose.runtime.mutableStateOf(false)
    /** A mouse button (or a finger's press) is held on the PC now. */
    val held: Boolean get() = mouseButtons != 0 || pressed
    /** Where the pointer is on the dial now (screen pixels). */
    fun pointerOnScreen(): androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset(screenX(u), screenY(v))

    private fun changed() { moves.intValue++; onChange() }

    fun applyTo(view: View) {
        view.pivotX = view.width / 2f; view.pivotY = view.height / 2f
        view.scaleX = zoom; view.scaleY = zoom
        view.translationX = tx; view.translationY = ty
    }

    fun screenX(uu: Float) = cx + (uu - 0.5f) * baseW * zoom + tx
    fun screenY(vv: Float) = cy + (vv - 0.5f) * baseH * zoom + ty
    private fun toU(x: Float) = (x - cx - tx) / (baseW * zoom) + 0.5f
    private fun toV(y: Float) = (y - cy - ty) / (baseH * zoom) + 0.5f

    /** Zooms by [factor] keeping the desktop point under the screen point (px, py) where it is. */
    fun zoomAt(factor: Float, px: Float, py: Float) {
        val pu = toU(px); val pv = toV(py)
        zoom = (zoom * factor).coerceIn(1f, 8f)
        tx = px - cx - (pu - 0.5f) * baseW * zoom
        ty = py - cy - (pv - 0.5f) * baseH * zoom
        clamp(); changed()
    }

    /** The watch's own zoom (the bezel): around the middle of the dial, whatever the mouse is doing. */
    fun zoomAtCentre(factor: Float) = zoomAt(factor, cx, cy)

    fun pan(dx: Float, dy: Float) { tx += dx; ty += dy; clamp(); changed() }

    fun reset() { zoom = 1f; tx = 0f; ty = 0f; changed() }

    /** Never moved so far that the picture leaves the dial: an edge may come to the centre, no further. */
    private fun clamp() {
        val mx = max(0f, baseW * zoom / 2f); val my = max(0f, baseH * zoom / 2f)
        tx = tx.coerceIn(-mx, mx); ty = ty.coerceIn(-my, my)
    }

    private fun sendPointer() {
        moves.intValue++
        conn.sendMousePosition((u * streamW).toInt().toShort(), (v * streamH).toInt().toShort(), streamW.toShort(), streamH.toShort())
    }

    /** The pointer to a screen point (a finger). */
    fun pointTo(x: Float, y: Float) {
        u = toU(x).coerceIn(0f, 1f); v = toV(y).coerceIn(0f, 1f)
        sendPointer()
    }

    fun button(b: Byte, down: Boolean) { if (down) conn.sendMouseButtonDown(b) else conn.sendMouseButtonUp(b) }

    // ---- touch ------------------------------------------------------------------------------------------------------
    private var downX = 0f; private var downY = 0f; private var downAt = 0L
    private var dragging = false; private var pressed = false; private var twoFinger = false
    private var lastSpan = 0f; private var lastMidX = 0f; private var lastMidY = 0f
    private var longPress: Runnable? = null

    /** One finger operates the desktop; two fingers zoom and move the view. */
    fun touch(view: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downAt = e.eventTime; dragging = false; pressed = false; twoFinger = false
                val lp = Runnable { if (!dragging && !twoFinger) { pointTo(downX, downY); button(MouseButtonPacket.BUTTON_RIGHT, true); button(MouseButtonPacket.BUTTON_RIGHT, false); pressedRight = true } }
                longPress = lp; view.postDelayed(lp, 500)
                pressedRight = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                twoFinger = true; cancelLong(view)
                if (pressed) { button(MouseButtonPacket.BUTTON_LEFT, false); pressed = false }
                if (e.pointerCount >= 2) { lastSpan = span(e); lastMidX = midX(e); lastMidY = midY(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                if (twoFinger && e.pointerCount >= 2) {
                    val s = span(e); val mx = midX(e); val my = midY(e)
                    if (lastSpan > 0f && s > 0f) zoomAt(s / lastSpan, mx, my)
                    pan(mx - lastMidX, my - lastMidY)
                    lastSpan = s; lastMidX = mx; lastMidY = my
                } else if (!twoFinger) {
                    if (!dragging && hypot(e.x - downX, e.y - downY) > SLOP) {
                        dragging = true; cancelLong(view)
                        if (!pressedRight) { pointTo(downX, downY); button(MouseButtonPacket.BUTTON_LEFT, true); pressed = true }
                    }
                    if (dragging && pressed) pointTo(e.x, e.y)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (e.pointerCount <= 2) { lastSpan = 0f }
            MotionEvent.ACTION_UP -> {
                cancelLong(view)
                if (pressed) { pointTo(e.x, e.y); button(MouseButtonPacket.BUTTON_LEFT, false); pressed = false }
                else if (!dragging && !twoFinger && !pressedRight) { pointTo(e.x, e.y); button(MouseButtonPacket.BUTTON_LEFT, true); button(MouseButtonPacket.BUTTON_LEFT, false) }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelLong(view)
                if (pressed) { button(MouseButtonPacket.BUTTON_LEFT, false); pressed = false }
            }
        }
        return true
    }

    private var pressedRight = false
    private fun cancelLong(view: View) { longPress?.let { view.removeCallbacks(it) }; longPress = null }
    private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    private fun midX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2f
    private fun midY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2f

    // ---- a paired mouse ---------------------------------------------------------------------------------------------
    private var mouseButtons = 0

    /**
     * A captured mouse, as at the PC: it moves the pointer, its buttons and its wheel are the PC's, Ctrl + wheel and
     * Ctrl + drag included (a page zooms, a selection grows on the PC; never the view here, 2026-12-04, the user:
     * the two were confused). The view is zoomed and moved by the watch's own ways only: the bezel, two fingers.
     */
    fun mouse(e: MotionEvent): Boolean {
        mouseSeen.value = true
        if (e.actionMasked == MotionEvent.ACTION_SCROLL) {
            val w = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (w != 0f) conn.sendMouseHighResScroll((w * 120).toInt().toShort())
            val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
            if (h != 0f) conn.sendMouseHighResHScroll((h * 120).toInt().toShort())
            return true
        }
        val dx = e.getAxisValue(MotionEvent.AXIS_RELATIVE_X); val dy = e.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
        if (dx != 0f || dy != 0f) mouseMove(dx, dy)
        forwardButtons(e.buttonState)
        return true
    }

    /**
     * A mouse's own move (device counts), in the PC's terms: as far across the desktop as on a 1920-wide screen at the
     * PC, whatever the zoom here, with a gentle acceleration as a desktop gives (slow = pixel-exact, a flick crosses
     * the screen). The view here never moves with it (the user, 2026-12-04: zoom and pan are the watch's touch, the
     * mouse is only the PC's): zoomed in, the pointer may leave the part in view, as it would leave a magnifier.
     */
    private fun mouseMove(dx: Float, dy: Float) {
        val speed = hypot(dx, dy)
        val gain = 1f + ((speed - ACCEL_FROM) * ACCEL).coerceIn(0f, ACCEL_MAX)
        val refH = REF_W * streamH / streamW
        u = (u + dx * gain / REF_W).coerceIn(0f, 1f); v = (v + dy * gain / refH).coerceIn(0f, 1f)
        sendPointer()
    }

    /** Button changes to the PC, at the watch's pointer (put there first, the first time). */
    private fun forwardButtons(b: Int) {
        for ((bit, button) in MOUSE) {
            val now = b and bit != 0; val was = mouseButtons and bit != 0
            if (now != was) { if (!synced) sync(); button(button, now) }
        }
        if (mouseButtons != b) moves.intValue++
        mouseButtons = b
    }

    private var synced = false

    /** The PC's pointer put where the watch's is (when the stream starts, and before a first click). */
    fun sync() { synced = true; sendPointer() }

    fun releaseAll() {
        for ((bit, button) in MOUSE) if (mouseButtons and bit != 0) button(button, false)
        mouseButtons = 0
        if (pressed) { button(MouseButtonPacket.BUTTON_LEFT, false); pressed = false }
        moves.intValue++
    }

    companion object {
        private const val SLOP = 12f
        /** The desktop width a mouse count is measured against (a PC's usual screen). */
        private const val REF_W = 1920f
        /** Acceleration: counts per event below which a move is 1:1, the gain per count above, and its cap (+). */
        private const val ACCEL_FROM = 3f
        private const val ACCEL = 0.07f
        private const val ACCEL_MAX = 1.3f
        private val MOUSE = listOf(
            MotionEvent.BUTTON_PRIMARY to MouseButtonPacket.BUTTON_LEFT,
            MotionEvent.BUTTON_SECONDARY to MouseButtonPacket.BUTTON_RIGHT,
            MotionEvent.BUTTON_TERTIARY to MouseButtonPacket.BUTTON_MIDDLE,
        )
    }
}
