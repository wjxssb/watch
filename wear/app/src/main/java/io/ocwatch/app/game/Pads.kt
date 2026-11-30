package io.ocwatch.app.game

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.limelight.binding.input.KeyboardTranslator
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.input.ControllerPacket
import com.limelight.nvstream.input.KeyboardPacket
import com.limelight.nvstream.input.MouseButtonPacket
import com.limelight.nvstream.jni.MoonBridge
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Controllers, keyboards and mice paired with the watch, passed on to the PC as they are: Sunshine makes a virtual
 * Xbox-style pad (uinput) per controller and types/moves with the keyboard and mouse. Every report is sent the moment
 * it arrives (no batching, no polling): the controller's own report rate is the only clock.
 */
class Pads(private val conn: NvConnection, private val onExit: () -> Unit) {
    private class Pad(val number: Short) {
        var buttons = 0
        var lt: Byte = 0; var rt: Byte = 0
        var lsx: Short = 0; var lsy: Short = 0; var rsx: Short = 0; var rsy: Short = 0
        var hat = 0                      // d-pad flags reported as a hat axis
        var exitSince = 0L               // Start+Select held since (the way out of the stream from a controller)
    }

    /** False on the desktop: a controller is only for games there (the keyboard and the mouse work the desktop). */
    var controllers = true
    private val pads = HashMap<Int, Pad>()
    private val keyboard = KeyboardTranslator()
    private var mouseButtons = 0

    private fun mask(): Short = pads.values.fold(0) { m, p -> m or (1 shl p.number.toInt()) }.toShort()

    private fun padFor(dev: InputDevice?): Pad? {
        dev ?: return null
        pads[dev.id]?.let { return it }
        val used = pads.values.map { it.number.toInt() }.toSet()
        val n = (0 until 4).firstOrNull { it !in used } ?: return null
        val p = Pad(n.toShort())
        pads[dev.id] = p
        val type = MoonBridge.guessControllerType(dev.vendorId, dev.productId)
        conn.sendControllerArrivalEvent(n.toByte(), mask(), type, ALL_BUTTONS, MoonBridge.LI_CCAP_ANALOG_TRIGGERS)
        return p
    }

    fun deviceRemoved(id: Int) {
        val p = pads.remove(id) ?: return
        p.buttons = 0; p.lt = 0; p.rt = 0; p.lsx = 0; p.lsy = 0; p.rsx = 0; p.rsy = 0; p.hat = 0
        send(p)
    }

    private fun send(p: Pad) {
        conn.sendControllerInput(p.number, mask(), p.buttons or p.hat, p.lt, p.rt, p.lsx, p.lsy, p.rsx, p.rsy)
    }

    private fun isPad(dev: InputDevice?, source: Int): Boolean =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
            (dev != null && dev.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD)

    /** A key from any paired device. True when it was the stream's (it never reaches the watch's own UI then). */
    fun key(e: KeyEvent): Boolean {
        val dev = e.device
        val down = e.action == KeyEvent.ACTION_DOWN
        if (isPad(dev, e.source) && dev?.isVirtual == false) {
            val flag = BUTTONS[e.keyCode]
            if (flag != null && !controllers) return true            // the desktop: a controller does nothing there
            if (flag != null) {
                val p = padFor(dev) ?: return true
                if (e.keyCode == KeyEvent.KEYCODE_BUTTON_L2) p.lt = if (down) 0xFF.toByte() else 0
                else if (e.keyCode == KeyEvent.KEYCODE_BUTTON_R2) p.rt = if (down) 0xFF.toByte() else 0
                else p.buttons = if (down) p.buttons or flag else p.buttons and flag.inv()
                checkExit(p)
                if (e.repeatCount == 0) send(p)
                return true
            }
        }
        // A mouse's side buttons arrive as BACK/FORWARD keys: they are mouse buttons on the PC.
        if (dev != null && dev.sources and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE &&
            (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_FORWARD)) {
            val b = if (e.keyCode == KeyEvent.KEYCODE_BACK) MouseButtonPacket.BUTTON_X1 else MouseButtonPacket.BUTTON_X2
            if (e.repeatCount == 0) if (down) conn.sendMouseButtonDown(b) else conn.sendMouseButtonUp(b)
            return true
        }
        if (dev != null && !dev.isVirtual && dev.sources and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD &&
            dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            val code = keyboard.translate(e.keyCode, e.deviceId)
            if (code.toInt() == 0) return false
            conn.sendKeyboardInput(code, if (down) KeyboardPacket.KEY_DOWN else KeyboardPacket.KEY_UP, modifiers(e), 0)
            return true
        }
        return false
    }

    private fun modifiers(e: KeyEvent): Byte {
        var m = 0
        if (e.isShiftPressed) m = m or KeyboardPacket.MODIFIER_SHIFT.toInt()
        if (e.isCtrlPressed) m = m or KeyboardPacket.MODIFIER_CTRL.toInt()
        if (e.isAltPressed) m = m or KeyboardPacket.MODIFIER_ALT.toInt()
        if (e.isMetaPressed) m = m or KeyboardPacket.MODIFIER_META.toInt()
        return m.toByte()
    }

    private fun checkExit(p: Pad) {
        val combo = ControllerPacket.PLAY_FLAG or ControllerPacket.BACK_FLAG
        if (p.buttons and combo == combo) {
            if (p.exitSince == 0L) p.exitSince = android.os.SystemClock.uptimeMillis()
        } else p.exitSince = 0
    }

    /** Called every frame-ish by the activity: Start+Select held 1.5 s leaves the stream. */
    fun tick() {
        val now = android.os.SystemClock.uptimeMillis()
        if (pads.values.any { it.exitSince != 0L && now - it.exitSince > 1500 }) {
            pads.values.forEach { it.exitSince = 0 }
            onExit()
        }
    }

    /** Sticks, triggers and the hat of a controller, and a mouse's wheel and (uncaptured) buttons. */
    fun motion(e: MotionEvent): Boolean {
        val dev = e.device
        if (isPad(dev, e.source) && e.action == MotionEvent.ACTION_MOVE) {
            if (!controllers) return true
            val p = padFor(dev) ?: return true
            val (lx, ly) = stick(e, dev!!, MotionEvent.AXIS_X, MotionEvent.AXIS_Y)
            // The right stick is Z/RZ on most pads, RX/RY on some (Xbox over Bluetooth on older stacks).
            val rz = dev.getMotionRange(MotionEvent.AXIS_Z) != null && dev.getMotionRange(MotionEvent.AXIS_RZ) != null
            val (rx, ry) = if (rz) stick(e, dev, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ) else stick(e, dev, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY)
            p.lsx = lx; p.lsy = ly; p.rsx = rx; p.rsy = ry
            p.lt = trigger(e, dev, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE) ?: p.lt
            p.rt = trigger(e, dev, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS) ?: p.rt
            val hx = e.getAxisValue(MotionEvent.AXIS_HAT_X); val hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
            if (dev.getMotionRange(MotionEvent.AXIS_HAT_X) != null) {
                p.hat = (if (hx < -0.5f) ControllerPacket.LEFT_FLAG else 0) or (if (hx > 0.5f) ControllerPacket.RIGHT_FLAG else 0) or
                    (if (hy < -0.5f) ControllerPacket.UP_FLAG else 0) or (if (hy > 0.5f) ControllerPacket.DOWN_FLAG else 0)
            }
            send(p)
            return true
        }
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (e.actionMasked == MotionEvent.ACTION_SCROLL) {
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL); val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
                if (v != 0f) conn.sendMouseHighResScroll((v * 120).toInt().toShort())
                if (h != 0f) conn.sendMouseHighResHScroll((h * 120).toInt().toShort())
                return true
            }
        }
        return false
    }

    /** A mouse while the stream holds the pointer: relative moves and its buttons. */
    fun captured(e: MotionEvent): Boolean {
        val dx = e.getAxisValue(MotionEvent.AXIS_RELATIVE_X); val dy = e.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
        if (dx != 0f || dy != 0f) conn.sendMouseMove(dx.toInt().toShort(), dy.toInt().toShort())
        if (e.actionMasked == MotionEvent.ACTION_SCROLL) {
            conn.sendMouseHighResScroll((e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120).toInt().toShort())
        }
        val b = e.buttonState
        for ((bit, button) in MOUSE) {
            val now = b and bit != 0; val was = mouseButtons and bit != 0
            if (now && !was) conn.sendMouseButtonDown(button) else if (!now && was) conn.sendMouseButtonUp(button)
        }
        mouseButtons = b
        return true
    }

    /** Only the mouse's buttons (it was released from the stream). */
    fun releaseMouse() {
        for ((bit, button) in MOUSE) if (mouseButtons and bit != 0) conn.sendMouseButtonUp(button)
        mouseButtons = 0
    }

    fun releaseAll() {
        for (p in pads.values) { p.buttons = 0; p.lt = 0; p.rt = 0; p.lsx = 0; p.lsy = 0; p.rsx = 0; p.rsy = 0; p.hat = 0; send(p) }
        for ((bit, button) in MOUSE) if (mouseButtons and bit != 0) conn.sendMouseButtonUp(button)
        mouseButtons = 0
    }

    private fun stick(e: MotionEvent, dev: InputDevice, ax: Int, ay: Int): Pair<Short, Short> {
        var x = e.getAxisValue(ax); var y = e.getAxisValue(ay)
        // Radial dead zone: the pad's own flat area, at least 7 %, so a resting stick sends nothing.
        val flat = maxOf(dev.getMotionRange(ax)?.flat ?: 0f, 0.07f)
        val m = hypot(x, y)
        if (m < flat) { x = 0f; y = 0f } else { val k = ((m - flat) / (1 - flat)).coerceAtMost(1f) / m; x *= k; y *= k }
        return (x * 0x7FFE).toInt().toShort() to (-y * 0x7FFE).toInt().toShort()
    }

    private fun trigger(e: MotionEvent, dev: InputDevice, a: Int, b: Int): Byte? {
        val axis = if (dev.getMotionRange(a) != null) a else if (dev.getMotionRange(b) != null) b else return null
        val v = e.getAxisValue(axis)
        return (if (abs(v) < 0.02f) 0 else (v.coerceIn(0f, 1f) * 255).toInt()).toByte()
    }

    companion object {
        private val BUTTONS = mapOf(
            KeyEvent.KEYCODE_BUTTON_A to ControllerPacket.A_FLAG, KeyEvent.KEYCODE_BUTTON_B to ControllerPacket.B_FLAG,
            KeyEvent.KEYCODE_BUTTON_X to ControllerPacket.X_FLAG, KeyEvent.KEYCODE_BUTTON_Y to ControllerPacket.Y_FLAG,
            KeyEvent.KEYCODE_BUTTON_L1 to ControllerPacket.LB_FLAG, KeyEvent.KEYCODE_BUTTON_R1 to ControllerPacket.RB_FLAG,
            KeyEvent.KEYCODE_BUTTON_L2 to 0, KeyEvent.KEYCODE_BUTTON_R2 to 0,
            KeyEvent.KEYCODE_BUTTON_THUMBL to ControllerPacket.LS_CLK_FLAG, KeyEvent.KEYCODE_BUTTON_THUMBR to ControllerPacket.RS_CLK_FLAG,
            KeyEvent.KEYCODE_BUTTON_START to ControllerPacket.PLAY_FLAG, KeyEvent.KEYCODE_BUTTON_SELECT to ControllerPacket.BACK_FLAG,
            KeyEvent.KEYCODE_BACK to ControllerPacket.BACK_FLAG, KeyEvent.KEYCODE_MENU to ControllerPacket.PLAY_FLAG,
            KeyEvent.KEYCODE_BUTTON_MODE to ControllerPacket.SPECIAL_BUTTON_FLAG,
            KeyEvent.KEYCODE_DPAD_UP to ControllerPacket.UP_FLAG, KeyEvent.KEYCODE_DPAD_DOWN to ControllerPacket.DOWN_FLAG,
            KeyEvent.KEYCODE_DPAD_LEFT to ControllerPacket.LEFT_FLAG, KeyEvent.KEYCODE_DPAD_RIGHT to ControllerPacket.RIGHT_FLAG,
            KeyEvent.KEYCODE_DPAD_CENTER to ControllerPacket.A_FLAG,
        )
        private const val ALL_BUTTONS = ControllerPacket.A_FLAG or ControllerPacket.B_FLAG or ControllerPacket.X_FLAG or
            ControllerPacket.Y_FLAG or ControllerPacket.UP_FLAG or ControllerPacket.DOWN_FLAG or ControllerPacket.LEFT_FLAG or
            ControllerPacket.RIGHT_FLAG or ControllerPacket.LB_FLAG or ControllerPacket.RB_FLAG or ControllerPacket.PLAY_FLAG or
            ControllerPacket.BACK_FLAG or ControllerPacket.LS_CLK_FLAG or ControllerPacket.RS_CLK_FLAG or ControllerPacket.SPECIAL_BUTTON_FLAG
        private val MOUSE = listOf(
            MotionEvent.BUTTON_PRIMARY to MouseButtonPacket.BUTTON_LEFT,
            MotionEvent.BUTTON_SECONDARY to MouseButtonPacket.BUTTON_RIGHT,
            MotionEvent.BUTTON_TERTIARY to MouseButtonPacket.BUTTON_MIDDLE,
        )
    }
}
