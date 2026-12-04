package io.ocwatch.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay

/*
 * Immersive operation screens (live windows, documents, pictures, explainers): the dial is all content. Every tool
 * lives behind the lock (童锁):
 *  - locked (the default): nothing is drawn over the content; any touch brings the lock (and the clock) up for a
 *    moment, then they fade away again;
 *  - tap the lock: the tools appear (unlocked) and stay; tap it again: they hide (locked).
 * What "locked" means for touches is the screen's own business (a live window then gives every drag to the program).
 */

/** Whether the app's clock is hidden: on immersive screens there is no clock at all, only the lock. */
object Immersive {
    private var screens by mutableIntStateOf(0)
    val clockHidden: Boolean get() = screens > 0
    internal fun enter() { screens++ }
    internal fun leave() { screens = (screens - 1).coerceAtLeast(0) }
}

class Chrome(shown: Boolean) {
    /** The tools are out (unlocked). */
    var shown by mutableStateOf(shown)
    /** The lock is up for a moment after a touch (locked). */
    var peek by mutableStateOf(true)
    internal var pokes by mutableIntStateOf(0)

    /** The latest touch began while the lock was away (it only brought the lock up). */
    var touchedHidden = false
        private set

    /** A touch anywhere: the lock comes up (and goes again after a while). */
    fun poke() { touchedHidden = !lockVisible; peek = true; pokes++ }

    fun toggle() { shown = !shown; poke() }

    val lockVisible: Boolean get() = shown || peek
}

private const val PEEK_MS = 2600L
/** What goes out of the lock's place takes this long; what comes in waits for it. */
internal const val LOCK_SWAP_MS = 140

/** The screen's chrome, starting with the tools [shown] or not; the lock fades [PEEK_MS] after the last touch. */
@Composable
fun rememberChrome(key: Any?, shown: Boolean = false): Chrome {
    val c = remember(key) { Chrome(shown) }
    LaunchedEffect(c, c.pokes, c.shown) {
        if (!c.shown) { delay(PEEK_MS); c.peek = false }
    }
    // No clock on these screens: the dial is content edge to edge, with the small lock as the only mark.
    DisposableEffect(c) { Immersive.enter(); onDispose { Immersive.leave() } }
    return c
}

/**
 * Who wants the dial lit. The screen stays on while any of them does, so one letting go does not put it out from
 * under another: a film went dark the moment the agent finished working, because both set the same flag
 * (Codex on #1, round 5).
 */
object ScreenAwake {
    private val reasons = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    fun hold(view: android.view.View, reason: String, on: Boolean) {
        if (on) reasons.add(reason) else reasons.remove(reason)
        view.keepScreenOn = reasons.isNotEmpty()
    }
}

/** A full-screen work surface (marking, a terminal): no clock over it. */
@Composable
fun NoClock() {
    DisposableEffect(Unit) { Immersive.enter(); onDispose { Immersive.leave() } }
}

/** Sees every touch on the screen (without taking it) so the lock can come up. */
fun Modifier.pokesChrome(c: Chrome): Modifier = pointerInput(c) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        c.poke()
    }
}

/** The lock's place on the dial (its centre and a finger-sized radius), in pixels, for a screen [width] wide. */
fun lockSpot(width: Float, density: Float): Pair<androidx.compose.ui.geometry.Offset, Float> =
    androidx.compose.ui.geometry.Offset(width / 2f, (10f + 11f) * density) to 26f * density

/**
 * The lock itself, at the top: a small dark disc; closed and accent-coloured while the tools are hidden, open while
 * they are out. [label] (a short status, a hint) may ride beside it.
 */
@Composable
fun BoxScope.ChromeLock(c: Chrome, modifier: Modifier = Modifier, whenShown: Boolean = true, onToggle: (shown: Boolean) -> Unit = {}) {
    val ctx = LocalContext.current
    AnimatedVisibility(
        // [whenShown] false: the screen's own tool bar carries the lock while the tools are out.
        if (c.shown) whenShown else c.peek, modifier.align(Alignment.TopCenter).padding(top = 10.dp),
        // A screen's own tool bar may stand where the lock does: the lock comes once that has gone (and goes as fast).
        enter = fadeIn(tween(180, delayMillis = LOCK_SWAP_MS)) + scaleIn(tween(180, delayMillis = LOCK_SWAP_MS), initialScale = 0.8f),
        exit = fadeOut(tween(LOCK_SWAP_MS)) + scaleOut(tween(LOCK_SWAP_MS), targetScale = 0.8f),
    ) {
        Box(
            Modifier.size(22.dp).clip(CircleShape).background(if (c.shown) Color(0xE62E2E35) else T.c.accent)
                .clickable { Haptics.click(ctx); c.toggle(); onToggle(c.shown) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (c.shown) Ic.Unlock else Ic.Lock, if (c.shown) "Fold the tools" else "Show tools", Modifier.size(11.dp),
                tint = if (c.shown) T.c.text else T.c.onAccent,
            )
        }
    }
}

/** A short note that shows for a moment while the tools are hidden (a page number, a step's name). */
@Composable
fun BoxScope.ChromeNote(text: String, key: Any?, c: Chrome, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first) { first = false; return@LaunchedEffect } // not on opening, only when it changes
        visible = true
        delay(1300)
        visible = false
    }
    AnimatedVisibility(visible && !c.shown && text.isNotEmpty(), modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), enter = fadeIn(), exit = fadeOut()) {
        Text(
            text, style = T.t.tiny, color = T.c.text, maxLines = 1,
            modifier = Modifier.clip(CircleShape).background(Color(0xE6151518)).padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
