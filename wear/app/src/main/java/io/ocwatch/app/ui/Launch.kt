package io.ocwatch.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.hierarchicalFocusGroup
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/*
 * The way in, said by one mark and the ring round it, without words (the user, 2026-12-21): the prompt breathes while
 * the watch joins the network, turns into a link while it reaches the PC, the ring closes on a check, and the
 * conversation comes up under it. Words and buttons appear only when the wearer has something to decide.
 *
 * One ring, one mark, one clock: every state is the same drawing with other numbers, so each move starts from where the
 * last one was. The clock is read while drawing only (nothing recomposes) and stops when nothing moves.
 */

/** Where the way in stands. */
enum class LaunchStage { Joining, Linking, Connected, Problem }

/** What is known, for [stageOf]: the wearer's way ([tailscale] or straight), the node's own word for itself, and the pairing. */
data class LaunchFacts(val tailscale: Boolean, val node: String, val paired: Boolean) {
    val nodeUp: Boolean get() = !tailscale || node == "running"
}

/** How long joining the network, and then reaching the PC, may take before the wearer is told. It goes on being tried. */
internal const val JOIN_PATIENCE_MS = 20_000L
internal const val LINK_PATIENCE_MS = 10_000L

/** The stage the facts say. [late]: this part has taken longer than its patience. */
fun stageOf(f: LaunchFacts, late: Boolean): LaunchStage = when {
    f.nodeUp && f.paired -> LaunchStage.Connected
    f.tailscale && f.node == "error" -> LaunchStage.Problem
    late -> LaunchStage.Problem
    f.nodeUp -> LaunchStage.Linking
    else -> LaunchStage.Joining
}

/** Each mark is held this long before the next, so a fast start is one mark and not a flicker of three. */
internal const val MARK_HOLD_MS = 450L

/**
 * How long to go on showing [shown] (on screen for [since] ms) before [next] takes its place. Arriving and failing are
 * said at once; reaching the PC waits its turn, and is skipped when the PC answers meanwhile.
 */
fun holdFor(shown: LaunchStage, next: LaunchStage, since: Long): Long =
    if (shown == LaunchStage.Joining && next == LaunchStage.Linking) (MARK_HOLD_MS - since).coerceAtLeast(0) else 0

/** In within this long: no ceremony, the conversation just comes up. */
internal const val QUICK_MS = 700L

/** A link that is back within this long was never away. */
private const val BLINK_MS = 350L

/** One thing the wearer can do about a problem. The first is the one to do. */
class LaunchAction(val icon: ImageVector, val description: String, val onClick: () -> Unit)

/**
 * The way-in screen. [title] and [note] are shown only with [stage] Problem or when [words] asks for them (something to
 * do on another device); otherwise they are what a screen reader hears.
 */
@Composable
fun LaunchScreen(
    stage: LaunchStage,
    title: String,
    note: String,
    actions: List<LaunchAction> = emptyList(),
    onOptions: (() -> Unit)? = null,
    mark: ImageVector? = null,
    words: Boolean = false,
    modifier: Modifier = Modifier,
) {
    NoClock()
    val speaks = words || stage == LaunchStage.Problem
    val accent = T.c.accent
    val moving = stage == LaunchStage.Joining || stage == LaunchStage.Linking || stage == LaunchStage.Connected
    var clock by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var last = 0L
        while (true) withFrameNanos { now ->
            if (last != 0L) clock += ((now - last) / 1e9f).coerceAtMost(0.05f)
            last = now
        }
    }
    val slow = tween<Float>(420, easing = FastOutSlowInEasing)
    val breath by animateFloatAsState(if (stage == LaunchStage.Joining) 1f else 0f, slow, label = "breath")
    val arc by animateFloatAsState(when (stage) { LaunchStage.Linking -> 62f; LaunchStage.Connected -> 121f; else -> 0f }, tween(if (stage == LaunchStage.Connected) 300 else 420, easing = FastOutSlowInEasing), label = "arc")
    val glow by animateFloatAsState(if (stage == LaunchStage.Connected) 1f else 0f, tween(320, easing = FastOutSlowInEasing), label = "glow")
    val lift by animateFloatAsState(if (speaks) 1f else 0f, slow, label = "lift")
    val tone by animateColorAsState(
        when (stage) { LaunchStage.Problem -> T.c.yellow; LaunchStage.Connected -> T.c.green; else -> accent }, tween(320), label = "tone",
    )
    val line = T.c.line
    Box(
        modifier.fillMaxSize().background(T.c.bg)
            .semantics { contentDescription = listOf(title, note).filter { it.isNotEmpty() }.joinToString(". ") },
    ) {
        Box(Modifier.align(Alignment.Center).graphicsLayer { translationY = -lift * 40.dp.toPx() }.size(132.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) { ring(clock, breath, arc, glow, tone, line) }
            AnimatedContent(
                mark ?: when (stage) {
                    LaunchStage.Joining -> Ic.Prompt
                    LaunchStage.Linking -> Ic.Link
                    LaunchStage.Connected -> Ic.Check
                    LaunchStage.Problem -> Ic.Warn
                },
                label = "mark", contentAlignment = Alignment.Center,
                transitionSpec = {
                    (fadeIn(tween(240, 60)) + scaleIn(tween(300, 40, FastOutSlowInEasing), initialScale = 0.6f))
                        .togetherWith(fadeOut(tween(160)) + scaleOut(tween(200), targetScale = 0.7f))
                },
            ) { ic ->
                Icon(ic, null, Modifier.size(32.dp).graphicsLayer { alpha = 1f - breath * 0.3f * (0.5f - 0.5f * cos(clock * 2f * PI.toFloat() / PULSE_S)) }, tint = tone)
            }
        }
        // With something to do on the dial the other ways are the second button; without, a faint mark at the foot.
        val beside = actions.isNotEmpty() && onOptions != null
        LaunchWords(speaks, title, note, if (beside) actions + LaunchAction(Ic.Sliders, "Other ways to connect", onOptions!!) else actions)
        if (onOptions != null && !(speaks && beside)) QuietOption(Ic.Sliders, "Other ways to connect", afterMs = if (speaks) 0 else OPTIONS_AFTER_MS, onOptions)
    }
}

/** One breath of the prompt, in seconds; two soft rings leave it in that time. */
private const val PULSE_S = 2.4f
private const val OPTIONS_AFTER_MS = 2500L

/** The ring: soft circles leaving the mark ([breath]), three arcs going round ([arc] degrees each, closed at 120), a glow on arriving. */
private fun DrawScope.ring(clock: Float, breath: Float, arc: Float, glow: Float, tone: Color, line: Color) {
    val r = 37.dp.toPx()
    val w = 2.2.dp.toPx()
    if (glow > 0f) drawCircle(Brush.radialGradient(0f to tone.copy(alpha = 0.22f * glow), 0.62f to tone.copy(alpha = 0.10f * glow), 1f to Color.Transparent, center = center, radius = size.minDimension / 2f), size.minDimension / 2f)
    if (breath > 0f) for (k in 0..1) {
        val p = (clock / PULSE_S + k * 0.5f) % 1f
        drawCircle(tone.copy(alpha = breath * 0.62f * (p * 9f).coerceAtMost(1f) * (1f - p).pow(1.5f)), 23.dp.toPx() + p * 38.dp.toPx(), style = Stroke((2.4f - 1.2f * p).dp.toPx()))
    }
    drawCircle(line.copy(alpha = 0.75f * (1f - breath * 0.85f)), r, style = Stroke(w))
    if (arc > 0.5f) {
        val at = Offset(center.x - r, center.y - r)
        val box = Size(r * 2, r * 2)
        // The arcs reach out and draw in a little as they go round; closing, they only grow.
        val sweep = if (arc >= 100f) arc else arc + 12f * sin(clock * 2.6f) * (arc / 62f)
        for (k in 0..2) drawArc(tone.copy(alpha = if (arc >= 100f) 1f else 1f - k * 0.26f), clock * 190f + k * 120f - 90f, sweep, false, at, box, style = Stroke(w, cap = StrokeCap.Round))
    }
}

@Composable
private fun BoxScope.LaunchWords(shown: Boolean, titleNow: String, noteNow: String, actionsNow: List<LaunchAction>) {
    // Going out, they stay what they were: new words are never seen for the blink it takes them to fade.
    val kept = remember { arrayOf<Any>(titleNow, noteNow, actionsNow) }
    if (shown) { kept[0] = titleNow; kept[1] = noteNow; kept[2] = actionsNow }
    val title = kept[0] as String
    val note = kept[1] as String
    @Suppress("UNCHECKED_CAST") val actions = kept[2] as List<LaunchAction>
    androidx.compose.animation.AnimatedVisibility(
        shown, Modifier.align(Alignment.TopCenter).padding(top = 107.dp),
        enter = fadeIn(tween(260, 160)), exit = fadeOut(tween(140)),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 150.dp)) {
            if (title.isNotEmpty()) Text(title, style = T.t.small.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp), color = T.c.text, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note.isNotEmpty()) Text(note, style = T.t.tiny.copy(fontWeight = FontWeight.Normal, letterSpacing = 0.5.sp), color = T.c.muted.copy(alpha = 0.8f), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (actions.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    actions.forEachIndexed { i, a ->
                        RoundAction(a.icon, size = 36.dp, container = if (i == 0) T.c.accent else T.c.surfaceHi, tint = if (i == 0) T.c.onAccent else T.c.text, description = a.description, onClick = a.onClick)
                    }
                }
            }
        }
    }
}

/** A way out few need: a faint mark at the foot of the dial, there once the wait has become one. The finger's room is larger than the mark. */
@Composable
fun BoxScope.QuietOption(icon: ImageVector, description: String, afterMs: Long = 0, onClick: () -> Unit) {
    val ctx = LocalContext.current
    var there by remember { mutableStateOf(afterMs == 0L) }
    LaunchedEffect(afterMs) { delay(afterMs); there = true }
    val alpha by animateFloatAsState(if (there) 0.6f else 0f, tween(500), label = "option")
    if (!there) return
    Box(
        Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp).size(44.dp, 34.dp).clip(CircleShape)
            .clickable(remember { MutableInteractionSource() }, null, onClickLabel = description) { Haptics.tick(ctx); onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, Modifier.size(15.dp).graphicsLayer { this.alpha = alpha }, tint = T.c.muted) }
}

/**
 * Lays the way in over [content] and takes it away once connected. [content] exists from the first connection on and
 * stays, under the way in, when the link has to be made again (the watch was away): the wearer comes back to where they
 * were, not to the first page. [target] is what the facts say now; [overlay] draws the stage it is given.
 */
@Composable
fun LaunchOver(target: LaunchStage, key: Any?, content: @Composable () -> Unit, overlay: @Composable (LaunchStage) -> Unit) {
    val ctx = LocalContext.current
    // Always from the prompt: it is what the system's launch window shows, so the first frame changes nothing.
    var shown by remember(key) { mutableStateOf(if (target == LaunchStage.Problem) target else LaunchStage.Joining) }
    var mounted by remember(key) { mutableStateOf(false) }
    val cover = remember(key) { Animatable(1f) }
    // Not state: read by the effects only.
    val times = remember(key) { longArrayOf(System.nanoTime(), System.nanoTime()) }     // the way in began, the mark shown came up
    // Back in the app a moment ago: a link that is down has been down, so its cover is there from the first frame.
    // Later than that a link that blinks (another network) is given a moment before anything is covered.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val back = remember(key) { longArrayOf(System.nanoTime()) }
    androidx.compose.runtime.DisposableEffect(owner, key) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_START) back[0] = System.nanoTime() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val fresh = target != LaunchStage.Connected && System.nanoTime() - back[0] < 1_500_000_000L
    LaunchedEffect(key, target) {
        if (target == LaunchStage.Connected && mounted && cover.value == 0f) return@LaunchedEffect      // it only blinked
        if (target != LaunchStage.Connected && cover.value < 1f && !fresh) delay(BLINK_MS)
        val now = System.nanoTime()
        if (target != LaunchStage.Connected && cover.value < 1f) {
            // Away again (the conversation under it cannot be reached): counted from now.
            times[0] = now
            times[1] = now
            shown = target
            if (fresh) cover.snapTo(1f) else cover.animateTo(1f, tween(160))
            return@LaunchedEffect
        }
        delay(holdFor(shown, target, (now - times[1]) / 1_000_000))
        val ceremony = target == LaunchStage.Connected && (System.nanoTime() - times[0]) / 1_000_000 > QUICK_MS
        if (target != LaunchStage.Connected || ceremony) {
            if (shown != target) times[1] = System.nanoTime()
            shown = target
        }
        if (target != LaunchStage.Connected) return@LaunchedEffect
        if (ceremony) {
            delay(300)                      // the ring has closed on the check
            Haptics.tick(ctx)
            delay(90)
        }
        // The conversation is put together while the picture stands still, then uncovered.
        mounted = true
        withFrameNanos { }
        withFrameNanos { }
        cover.animateTo(0f, tween(if (ceremony) 300 else 200, easing = FastOutSlowInEasing))
    }
    val covered by remember(key) { derivedStateOf { cover.value > 0f } }
    Box(Modifier.fillMaxSize()) {
        if (mounted) Box(Modifier.fillMaxSize().hierarchicalFocusGroup(active = !covered)) { content() }
        // Going back leaves the app: it never turns a page of the conversation nobody can see.
        BackHandler(enabled = mounted && covered) { (ctx as? android.app.Activity)?.moveTaskToBack(true) }
        if (covered || fresh) Box(
            // What is under it is not for touching yet.
            Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }.graphicsLayer {
                val c = if (fresh) 1f else cover.value
                alpha = c
                val s = 1f + (1f - c) * 0.08f
                scaleX = s
                scaleY = s
            },
        ) { overlay(if (covered) shown else target) }
    }
}
