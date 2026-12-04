package io.ocwatch.app.ui

import android.hardware.input.InputManager
import android.view.InputDevice
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/*
 * How well the link carries a live picture (a game, the desktop, a window), said by a mark rather than by words over
 * the picture: four dots growing like a signal's bars, as many lit as the link is good, all of them in the colour of
 * that level (green, lime, amber, red), the rest faint. It is a tool like the others: it rides in the unlocked tool
 * capsule and is never drawn while the screen is locked (the picture is then all picture).
 */

/** Link levels: 4 well · 3 fine · 2 strained · 1 barely (or reconnecting) · 0 not known yet. */
fun signalColor(level: Int): Color = when (level) {
    4 -> Color(0xFF5FD38D)
    3 -> Color(0xFFB7DA5E)
    2 -> Color(0xFFF2B441)
    1 -> Color(0xFFF0645A)
    else -> Color(0x80FFFFFF)
}

private fun signalWords(level: Int) = when (level) {
    4 -> "Connection good"
    3 -> "Connection fine"
    2 -> "Connection strained"
    1 -> "Connection poor"
    else -> "Connection being checked"
}

/** The four dots, about 19 x 5 dp: as small as a status-bar mark. */
@Composable
fun SignalDots(level: Int, modifier: Modifier = Modifier) {
    val tone by animateColorAsState(signalColor(level), tween(450), label = "signal")
    // Not known yet: the dots breathe together, faintly (finding out), never a false "good" or "bad".
    val breathe = if (level == 0) rememberInfiniteTransition(label = "signal0")
        .animateFloat(0.25f, 0.6f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "b").value else 1f
    Canvas(modifier.size(19.dp, 6.dp).semantics { contentDescription = signalWords(level) }) {
        val d = floatArrayOf(2.6f, 3.2f, 3.8f, 4.4f).map { it.dp.toPx() }
        val gap = 1.6.dp.toPx()
        val total = d.sum() + gap * 3
        var x = (size.width - total) / 2f
        val bottom = size.height - 0.6.dp.toPx()
        for (i in 0 until 4) {
            val r = d[i] / 2f
            val c = when {
                level == 0 -> Color.White.copy(alpha = breathe)
                i < level -> tone
                else -> Color.White.copy(alpha = 0.2f)
            }
            drawCircle(c, r, Offset(x + r, bottom - r))
            x += d[i] + gap
        }
    }
}

/**
 * [raw] as shown: a worse level at once, a better one only once it has held for [settleMs] (the dots never flicker
 * between two levels with every reading).
 */
@Composable
fun rememberSteadyLevel(raw: Int, settleMs: Long = 3000): Int {
    var shown by remember { mutableIntStateOf(raw) }
    LaunchedEffect(raw) {
        if (raw == 0 || shown == 0 || raw < shown) shown = raw
        else if (raw > shown) { delay(settleMs); shown = raw }
    }
    return shown
}

/**
 * Where a paired mouse points: a tiny ring of the same size whatever the zoom (the PC's own arrow shrinks with the
 * picture until it is lost), about a letter's size (the user, 2026-12-04: the dial has little room; the first one,
 * 14 dp with a thick rim, was too big). A hairline of white over a hairline of dark, so it is seen on light and dark
 * alike; hollow, so the very point under it stays visible; a held button fills it, a little smaller, like a press.
 * [at] and [pressed] are read while drawing only: a moving mouse redraws the ring, never the screen around it.
 */
@Composable
fun PointerRing(at: () -> Offset?, pressed: () -> Boolean = { false }, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val p = at() ?: return@Canvas
        val down = pressed()
        val r = (if (down) 3.2f else 4f).dp.toPx()
        drawCircle(Color.Black.copy(alpha = 0.5f), r, p, style = Stroke(1.8.dp.toPx()))
        if (down) drawCircle(Color.White.copy(alpha = 0.45f), r, p)
        drawCircle(Color.White, r, p, style = Stroke(0.9.dp.toPx()))
    }
}

/**
 * A keyboard or a mouse is paired and connected to the watch now (followed as devices come and go). [onRemoved] hears
 * every device that goes (a ring shown since a mouse's first move is put away with it, whatever the list said).
 */
@Composable
fun rememberDeskInput(onRemoved: () -> Unit = {}): State<Boolean> {
    val ctx = LocalContext.current
    val im = remember { ctx.getSystemService(InputManager::class.java) }
    val state = remember { mutableStateOf(deskInputAttached(im)) }
    DisposableEffect(im) {
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { state.value = deskInputAttached(im) }
            override fun onInputDeviceRemoved(id: Int) { state.value = deskInputAttached(im); onRemoved() }
            override fun onInputDeviceChanged(id: Int) { state.value = deskInputAttached(im) }
        }
        im.registerInputDeviceListener(l, null)
        onDispose { im.unregisterInputDeviceListener(l) }
    }
    return state
}

/** A real (not virtual) mouse, or a typing keyboard that is not a controller; the watch's own buttons do not count. */
fun deskInputAttached(im: InputManager): Boolean = im.inputDeviceIds.any { id ->
    val d = InputDevice.getDevice(id) ?: return@any false
    // Not "isExternal": a Samsung watch may not call a Bluetooth mouse external. Its own touch screen and keys are not
    // a mouse nor a typing keyboard, and its virtual keyboard is virtual.
    if (d.isVirtual) return@any false
    d.supportsSource(InputDevice.SOURCE_MOUSE) ||
        (d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC && !d.supportsSource(InputDevice.SOURCE_GAMEPAD))
}
