package io.ocwatch.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.MotionDurationScale
import io.ocwatch.app.App
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

/**
 * The clock of whatever goes round or breathes for as long as something takes. One for the whole app, [STEP_MS] a step,
 * and standing still when nothing shows it: every endless animation with a clock of its own draws the whole dial sixty
 * times a second for one small arc, and that was most of what the watch did while an answer came in.
 */
internal class Beat {
    var users by mutableIntStateOf(0)
    /** Those of them that go a long way in little time (a ring round the dial) and would be seen to jump at the pace of the rest. */
    var quick = 0
    val at = mutableLongStateOf(0L)

    /** Runs the clock for as long as it is called. */
    suspend fun run() {
        // The wearer has turned animations off: everything stands as it is drawn first.
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return
        val store = App.instance.store
        try {
            store.paced = true
            while (true) {
                withFrameMillis { at.longValue = it; store.onStep() }
                delay(if (App.instance.dark) 1_000 else if (quick > 0) QUICK_STEP_MS else STEP_MS)
            }
        } finally { store.paced = false }
    }

    private companion object {
        /** A little under three frames of the display, so that every third one is drawn; and under two, for every second one. */
        const val STEP_MS = 41L
        const val QUICK_STEP_MS = 24L
    }
}

internal val LocalBeat = staticCompositionLocalOf { Beat() }

/** Put once, at the root of the pages. */
@Composable
internal fun BeatRunner(beat: Beat) {
    val needed by remember(beat) { derivedStateOf { beat.users > 0 } }
    if (needed) LaunchedEffect(beat) { beat.run() }
}

@Composable
private fun beat(quick: Boolean): Beat {
    val beat = LocalBeat.current
    DisposableEffect(beat, quick) {
        beat.users++
        if (quick) beat.quick++
        onDispose {
            beat.users--
            if (quick) beat.quick--
        }
    }
    return beat
}

/** From 0 up to 1 every [ms], again and again. To be read while drawing (a Canvas, a graphicsLayer), not while composing. [quick]: see [Beat.quick]. */
@Composable
internal fun rememberTurn(ms: Int, quick: Boolean = false): () -> Float {
    val beat = beat(quick)
    return remember(beat, ms) { { (beat.at.longValue % ms).toFloat() / ms } }
}

/** Between [from] and [to] and back, [ms] each way; read as [rememberTurn]. */
@Composable
internal fun rememberBreath(ms: Int, from: Float, to: Float): () -> Float {
    val turn = rememberTurn(ms * 2)
    return remember(turn, from, to) { { breathAt(turn(), from, to) } }
}

/** [turn] 0 and 1: [from]; half-way: [to]; slowly at both ends, as breathing is. */
internal fun breathAt(turn: Float, from: Float, to: Float): Float =
    from + (to - from) * (0.5f - 0.5f * kotlin.math.cos(turn * 2f * Math.PI.toFloat()))
