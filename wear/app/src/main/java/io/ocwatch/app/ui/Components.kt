package io.ocwatch.app.ui

import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.toArgb
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.RevealValue
import androidx.wear.compose.material3.SwipeToReveal
import androidx.wear.compose.material3.rememberRevealState
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import kotlinx.coroutines.delay

// ------------------------------------------------------------------- haptics

object Haptics {
    var enabled = true
    private fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)

    private fun play(ctx: Context, effect: VibrationEffect) {
        if (!enabled) return
        runCatching { vibrator(ctx)?.vibrate(effect) }
    }

    fun tick(ctx: Context) = play(ctx, VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
    fun click(ctx: Context) = play(ctx, VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
    fun done(ctx: Context) = play(ctx, VibrationEffect.createWaveform(longArrayOf(0, 40, 70, 60), -1))
    fun attention(ctx: Context) = play(ctx, VibrationEffect.createWaveform(longArrayOf(0, 70, 90, 70, 90, 120), -1))
    fun fail(ctx: Context) = play(ctx, VibrationEffect.createWaveform(longArrayOf(0, 160, 80, 160), -1))
}

// --------------------------------------------------------------------- bezel

/**
 * The ring at the edge of the round screen. It carries state that would cost a
 * whole row on a rectangular UI: how full the context is (arc length), whether
 * the model is working (a comet travelling round the bezel) and whether the
 * session needs the wearer (pulsing colour).
 */
@Composable
fun Bezel(
    progress: Float = 0f,
    busy: Boolean = false,
    attention: Boolean = false,
    color: Color = T.c.accent,
    track: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), tween(600), label = "bezel")
    val turn = if (busy && !attention) rememberTurn(2400, quick = true) else null
    val pulse = if (attention) rememberBreath(700, 0.35f, 1f) else null
    val trackColor = T.c.line
    val warn = T.c.yellow
    Canvas(modifier.fillMaxSize()) {
        val w = 3.dp.toPx()
        val inset = w / 2 + 1.dp.toPx()
        val topLeft = Offset(inset, inset)
        val arc = Size(size.width - inset * 2, size.height - inset * 2)
        val stroke = Stroke(w, cap = StrokeCap.Round)
        if (attention) {
            drawArc(warn.copy(alpha = pulse?.invoke() ?: 1f), -90f, 360f, false, topLeft, arc, style = stroke)
            return@Canvas
        }
        if (track && (p > 0f)) drawArc(trackColor, -90f, 360f, false, topLeft, arc, style = Stroke(w))
        if (p > 0f) {
            val c = if (p > 0.9f) Color(0xFFE06C75) else if (p > 0.75f) warn else color
            drawArc(c.copy(alpha = if (busy) 0.45f else 0.9f), -90f, 360f * p, false, topLeft, arc, style = stroke)
        }
        if (busy) {
            rotate(360f * (turn?.invoke() ?: 0f)) {
                drawArc(
                    Brush.sweepGradient(0f to Color.Transparent, 0.18f to color.copy(alpha = 0.15f), 0.25f to color, 0.2501f to Color.Transparent, 1f to Color.Transparent),
                    0f, 90f, false, topLeft, arc, style = stroke,
                )
            }
        }
    }
}

// --------------------------------------------------------------------- where in the conversation

/**
 * The whole rim as the conversation's scroll bar, and nothing else on it: a faint ring is the whole conversation, read
 * clockwise from 12 o'clock, a bright segment is the part on the screen now (its length the share of it that is
 * shown), and what lies above it is filled in dimly, like a progress bar (at the end the ring is full). It goes by the
 * height of what is there (a long answer counts for its length, not as one row; rows not seen yet count as the average
 * of those seen). [earlier]: older messages exist that are not loaded yet; they take the first stretch after 12
 * o'clock, drawn dashed, so the top of what is loaded never looks like the start of the conversation.
 */
@Composable
internal fun RimPosition(state: TransformingLazyColumnState, rows: List<RimRow>, gap: androidx.compose.ui.unit.Dp, earlier: Boolean = false, modifier: Modifier = Modifier) {
    val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { gap.toPx() }
    val rowsNow by androidx.compose.runtime.rememberUpdatedState(rows)
    val at by remember(state) { derivedStateOf { readSpan(state, rowsNow, gapPx) } }
    val track = T.c.line
    val accent = T.c.accent
    Canvas(modifier.fillMaxSize()) {
        // Read while drawing: a scroll redraws the rim and composes nothing again.
        val (pos, len) = at ?: if (earlier) 0f to 1f else return@Canvas      // all of what is loaded fits: still say that more is earlier
        val w = 3.dp.toPx()
        val inset = w / 2 + 1.dp.toPx()
        val topLeft = Offset(inset, inset)
        val arc = Size(size.width - inset * 2, size.height - inset * 2)
        val gapDeg = if (earlier) 36f else 0f          // the part not loaded yet
        if (earlier) drawArc(track, -90f, gapDeg, false, topLeft, arc,
            style = Stroke(w, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(w, w * 1.6f))))
        drawArc(track.copy(alpha = 0.55f), -90f + gapDeg, 360f - gapDeg, false, topLeft, arc, style = Stroke(w))
        val room = 360f - gapDeg - 2f
        val sweep = if (len >= 1f) room else (room * len).coerceIn(14f, room * 0.92f)
        val from = (room - sweep) * pos
        // What was read above the screen fills in from the start (so the end is a full ring, never next to the top).
        if (from > 0.5f) drawArc(accent.copy(alpha = 0.3f), -90f + gapDeg + 1f, from, false, topLeft, arc, style = Stroke(w))
        drawArc(accent.copy(alpha = 0.95f), -90f + gapDeg + 1f + from, sweep, false, topLeft, arc, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** A row as the rim counts it. [what] makes its height: when that is something else it is another row, and has none until it is measured. */
internal class RimRow(val key: Any, val what: Any) {
    var height = 0
    var stamp = 0L
}

/**
 * Where the screen is in the list: (start 0..1 of the free travel, share shown 0..1), or null when it all fits. Content
 * height = the list's padding + every row (measured ones by their own height; the rest the average of the measured rows
 * in the list) + the spacing between rows. [rows]: every row, in order: heights follow a row wherever it moves.
 */
private fun readSpan(state: TransformingLazyColumnState, rows: List<RimRow>, gap: Float): Pair<Float, Float>? {
    val info = state.layoutInfo
    val items = info.visibleItems
    if (items.isEmpty() || rows.isEmpty() || (!state.canScrollBackward && !state.canScrollForward)) return null
    for (it in items) if (it.measuredHeight > 0) rows.getOrNull(it.index)?.takeIf { r -> r.key == it.key }?.height = it.measuredHeight
    var sum = 0f; var n = 0
    for (r in rows) if (r.height > 0) { sum += r.height; n++ }
    val average = if (n > 0) sum / n else 1f
    fun h(i: Int) = rows[i].height.let { if (it > 0) it.toFloat() else average }
    val count = minOf(rows.size, info.totalItemsCount)
    var total = info.beforeContentPadding.toFloat() + info.afterContentPadding + gap * (count - 1).coerceAtLeast(0)
    for (i in 0 until count) total += h(i)
    // Where the first row on the screen starts in the content, less how far it is above the top of the screen.
    val first = items.first()
    var y = info.beforeContentPadding.toFloat()
    for (i in 0 until minOf(first.index, count)) y += h(i) + gap
    val scrolled = y - first.offset
    val view = info.viewportSize.height.toFloat()
    // The list says it scrolls, so there is more than a screen, whatever the estimate (rows not measured yet).
    total = maxOf(total, view * 1.1f, scrolled + view + if (state.canScrollForward) view * 0.1f else 0f)
    val shown = (view / total).coerceIn(0.01f, 0.95f)
    val free = total - view
    val pos = when {
        !state.canScrollBackward -> 0f
        !state.canScrollForward -> 1f
        free <= 0f -> 0f
        else -> (scrolled / free).coerceIn(0f, 1f)
    }
    return pos to shown
}

// --------------------------------------------------------------------- lists

class ListCtx(val state: TransformingLazyColumnState, val spec: TransformationSpec)

/** Shrinks and fades a row as it nears the curved top and bottom of the screen. */
@Composable
fun TransformingLazyColumnItemScope.morph(spec: TransformationSpec): Modifier {
    val st = SurfaceTransformation(spec)
    return Modifier
        .transformedHeight(this, spec)
        .graphicsLayer { with(st) { applyContainerTransformation() } }
}

/**
 * For rows meant to be read (prose, code, pictures): the row follows the curve of the dial like any
 * other, and gets extra side room so that, in the middle band where reading happens, nothing is cut.
 */
@Composable
fun TransformingLazyColumnItemScope.reading(ctx: ListCtx): Modifier = morph(ctx.spec).padding(horizontal = 5.dp)

/** A point on the dial as the pages' saved state keeps it. */
internal val PointSaver = androidx.compose.runtime.saveable.listSaver<Offset, Float>({ listOf(it.x, it.y) }, { Offset(it[0], it[1]) })

/** How far the middle of row [index] is above the dial's; null when that row is not on the dial. */
private fun TransformingLazyColumnState.above(index: Int): Int? = layoutInfo.let { l ->
    l.visibleItems.firstOrNull { it.index == index }?.let { l.viewportSize.height / 2 - it.transformedHeight / 2 - it.offset }
}

/** Where a list stands: the row at its middle, and how far that row's own middle is above the dial's. */
internal fun TransformingLazyColumnState.standing(): Pair<Int, Int>? = anchorItemIndex.let { i -> above(i)?.let { i to it } }

/**
 * Puts the list where [standing] found it. The list's own way there lands up to a line of text off, for it sizes the row
 * as at another place on the dial (99, then 65, then 44 px over three returns to a page, 2026-12-22); the rest is
 * scrolled, before anything of it is drawn. (By then another row may be the one at the middle: a tall one is.)
 */
internal suspend fun TransformingLazyColumnState.stand(index: Int, offset: Int) {
    scrollToItem(index, offset)
    repeat(4) {
        val off = offset - (above(index) ?: return)
        if (off == 0) return
        scrollBy(off.toFloat())
    }
}

/** Whether the list stands there already. */
internal fun TransformingLazyColumnState.standsAt(index: Int, offset: Int): Boolean = above(index) == offset

/** Where a list stood when its page was last left (nowhere in particular: -1); [waiting] until it stands there again. */
private class ListPlace(val state: TransformingLazyColumnState, val index: Int, val offset: Int) {
    var waiting = index >= 0
    init { if (waiting) state.requestScrollToItem(index, offset) }
    fun now(): List<Int> = if (waiting) listOf(index, offset) else state.standing()?.toList() ?: listOf(-1, 0)
}

/**
 * A list's state, with its place kept as the page itself is. After the app was ended ([io.ocwatch.app.App]), and on
 * coming back from another page, the list may be there before what is in it: with no row yet to stand at, its place would
 * be the top. So it goes to its place once there are rows enough, unless the wearer has moved it meanwhile.
 */
@Composable
fun rememberListPlace(): TransformingLazyColumnState {
    val state = rememberTransformingLazyColumnState()
    val place = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.runtime.saveable.listSaver<ListPlace, Int>(
        save = { it.now() }, restore = { ListPlace(state, it[0], it[1]) },
    )) { ListPlace(state, -1, 0) }
    LaunchedEffect(place) {
        if (!place.waiting) return@LaunchedEffect
        withTimeoutOrNull(15_000) {
            // Rows come in steps, and the list gets there only once enough of them are under it as well.
            snapshotFlow { if (state.isScrollInProgress) null else state.layoutInfo.totalItemsCount }.first { rows ->
                rows == null || (rows > place.index && runCatching {
                    if (!state.standsAt(place.index, place.offset)) state.stand(place.index, place.offset)
                    state.standsAt(place.index, place.offset)
                }.getOrDefault(false))
            }
        }
        place.waiting = false
    }
    return state
}

@Composable
fun ListScreen(
    edgeLabel: String? = null,
    edgeIcon: ImageVector? = null,
    onEdge: (() -> Unit)? = null,
    edgeEnabled: Boolean = true,
    edgeStops: Boolean = false,
    edgeOverRim: Boolean = false,
    state: TransformingLazyColumnState = rememberListPlace(),
    snap: Boolean = false,
    overlay: @Composable BoxScope.() -> Unit = {},
    content: TransformingLazyColumnScope.(ListCtx) -> Unit,
) {
    val spec = rememberTransformationSpec()
    val ctx = remember(state, spec) { ListCtx(state, spec) }
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        val body: @Composable (PaddingValues) -> Unit = { padding ->
            // snap: the list comes to rest with one row centred (used for slide decks).
            if (snap) TransformingLazyColumn(
                state = state,
                contentPadding = padding,
                modifier = Modifier.fillMaxSize().turnToScroll(state),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
                flingBehavior = androidx.wear.compose.foundation.lazy.TransformingLazyColumnDefaults.snapFlingBehavior(state),
            ) { content(ctx) }
            else TransformingLazyColumn(
                state = state,
                contentPadding = padding,
                modifier = Modifier.fillMaxSize().turnToScroll(state),
                // A list shorter than the dial sits in the middle of it, not pushed against the top: on a round
                // screen a half-empty bottom reads as something missing (looked at 2026-12-03). A longer list is
                // unaffected: the alignment only has room to act when the content is smaller than the screen.
                verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content(ctx) }
        }
        // The main action is the foot of the dial, over the end of the list (room is left for it below the last row).
        ScreenScaffold(
            scrollState = state,
            // 13.dp of side room, not 11: a tall card (a next-step card, a tool with its files) reaches the top
            // and bottom of the reading band, where the dial has already begun to narrow, and two more points of
            // room keep its corners inside the glass (measured on the 438 px dial, 2026-12-03).
            contentPadding = PaddingValues(start = 13.dp, end = 13.dp, top = 26.dp, bottom = if (onEdge != null) 46.dp else 26.dp),
        ) { padding -> body(padding) }
        TopFade()
        BottomFade()
        if (onEdge != null) {
            // "At the end" = the last row is on screen (the curved list can report room to scroll even then).
            val atEnd by remember(state) {
                derivedStateOf { state.layoutInfo.visibleItems.lastOrNull()?.index?.let { it >= state.layoutInfo.totalItemsCount - 1 } ?: true }
            }
            FloatingAction(
                edgeLabel ?: "", edgeIcon, visible = atEnd, enabled = edgeEnabled, overRim = edgeOverRim,
                container = if (edgeStops) T.c.stop else T.c.accent, content = if (edgeStops) T.c.onStop else T.c.onAccent, onClick = onEdge,
            )
        }
        overlay()
    }
}

/**
 * The same at the bottom, lighter: rows leave the dial gradually instead of being sliced by its edge. [under]: how high
 * a button standing there reaches ([UNDER_ROUND], [UNDER_ACTION]); the text is gone just before it, not a line sooner.
 */
@Composable
fun BoxScope.BottomFade(under: Dp = 0.dp) {
    val bg = T.c.bg
    val solid by androidx.compose.animation.core.animateDpAsState(under, tween(220), label = "fade")
    androidx.compose.foundation.Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp)) {
        val soft = (if (solid > 12.dp) 12.dp else 24.dp - solid).toPx()
        val from = size.height - solid.toPx() - soft
        drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to bg, startY = from, endY = from + soft), Offset(0f, from), androidx.compose.ui.geometry.Size(size.width, size.height - from))
    }
}

/** What [BottomRound] and [FloatingAction] take of the foot of the dial. */
val UNDER_ROUND = 22.dp
internal val FOOT_TOP = 39.dp
/** The widest word and mark it carries: what the arc leaves free at their height. */
internal val FOOT_WORDS = 92.dp
val UNDER_ACTION = FOOT_TOP + 1.dp

/**
 * What reaches the curve of the dial goes out along it, instead of being cut off mid-letter by the edge: the corners of
 * a wide row near the top or the bottom, where the dial is narrower than the row. Under the rim's own marks.
 */
@Composable
fun BoxScope.RimFade() {
    val bg = T.c.bg
    // Only the last few dp: a letter near the edge stays readable until the edge is really there.
    Box(Modifier.matchParentSize().drawWithCache {
        val r = minOf(size.width, size.height) / 2f
        val rim = Brush.radialGradient(0f to Color.Transparent, 0.945f to Color.Transparent, 0.99f to bg, 1f to bg, center = Offset(size.width / 2f, size.height / 2f), radius = r)
        onDrawBehind { drawRect(rim) }
    })
}

/**
 * The one place for a small round button over a list: at the foot of the dial, against its edge, where the curve leaves
 * no room for a whole line anyway, and small, so the text keeps the dial (2026-12-21, the user: 它会挤压看文字; use with
 * BottomFade([UNDER_ROUND])). The finger's room is larger than the button, and what lights up under a finger is the
 * button, not that room (the same day: 方格形的和圆的并不匹配).
 */
@Composable
fun BoxScope.BottomRound(icon: ImageVector, description: String, tint: Color = T.c.accent, mark: Boolean = false, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val press = rememberPress(0.9f)
    Box(Modifier.align(Alignment.BottomCenter).size(56.dp, 34.dp).pressRoom(press) { Haptics.tick(ctx); onClick() }, contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.padding(bottom = ROUND_GAP).size(ROUND).pressScale(press)) {
            Box(Modifier.matchParentSize().clip(CircleShape).background(T.c.surfaceHi).pressGlow(press), contentAlignment = Alignment.Center) {
                Icon(icon, description, Modifier.size(12.dp), tint = tint)
            }
            // The mark sits on the button's rim, outside its round clip: inside it, the circle cut the dot into a
            // half-moon smudge at the top right (seen on the watch 2026-12-05). A ring of the page's black keeps it apart.
            androidx.compose.animation.AnimatedVisibility(
                mark, Modifier.align(Alignment.TopEnd).offset(x = 1.dp, y = (-1).dp),
                enter = androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 500f)),
                exit = androidx.compose.animation.scaleOut(),
            ) { Box(Modifier.size(8.dp).background(T.c.bg, CircleShape).padding(1.5.dp).background(T.c.accent, CircleShape)) }
        }
    }
}

private val ROUND = 20.dp
private val ROUND_GAP = 5.dp

/** Darkens the strip under the clock so scrolled content never tangles with the curved time text. */
@Composable
fun BoxScope.TopFade() {
    val bg = T.c.bg
    Box(
        Modifier.align(Alignment.TopCenter).fillMaxWidth().height(34.dp)
            .background(Brush.verticalGradient(0f to bg, 0.62f to bg.copy(alpha = 0.92f), 1f to Color.Transparent)),
    )
}

/**
 * A row with one action behind it. Swipe left to bring the action out and tap it, or keep swiping
 * to do it in one move; swipe back to put it away. This is the watch's own gesture for acting on
 * a list row, so it needs no extra button taking up room on the dial.
 */
@Composable
fun SwipeRow(
    label: String,
    icon: ImageVector,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = true,
    /** Change this to slide the row shut again, e.g. after the action was refused. */
    resetKey: Any? = null,
    content: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val container = if (destructive) Color(0xFFE5484D) else T.c.accent
    val onContainer = if (destructive) Color.White else T.c.onAccent
    val reveal = rememberRevealState()
    LaunchedEffect(resetKey) { if (resetKey != null) runCatching { reveal.animateTo(RevealValue.Covered) } }
    SwipeToReveal(
        revealState = reveal,
        primaryAction = {
            PrimaryActionButton(
                onClick = { Haptics.click(ctx); onAction() },
                icon = { Icon(icon, label, Modifier.size(20.dp), tint = onContainer) },
                text = { Text(label, style = T.t.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = onContainer, maxLines = 1) },
                containerColor = container,
                contentColor = onContainer,
            )
        },
        onSwipePrimaryAction = { Haptics.click(ctx); onAction() },
        modifier = modifier,
    ) { content() }
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier, sub: String? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        // "~" (the home folder) says nothing: left out everywhere.
        if (!sub.isNullOrEmpty() && sub.trim() != "~") Text(sub, style = T.t.tiny, color = T.c.muted, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Section(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = T.t.tiny, color = T.c.faint, maxLines = 1,
        modifier = modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 1.dp),
    )
}

/** An icon on a soft disc of its own colour: the way the watch's own apps mark a row. */
@Composable
fun IconDisc(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 30.dp) {
    Box(modifier.size(size).clip(CircleShape).background(tint.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.56f), tint = tint)
    }
}

/** The standard tappable row: icon, title, optional second line, optional trailing mark. */
@Composable
fun Item(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    sub: String? = null,
    trailing: String? = null,
    trailingIcon: ImageVector? = null,
    tint: Color = T.c.accent,
    titleColor: Color = T.c.text,
    subColor: Color = T.c.muted,
    selected: Boolean = false,
    enabled: Boolean = true,
    maxTitleLines: Int = 2,
    onClick: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(shape)
            .background(if (selected) T.c.accentDim.copy(alpha = 0.55f) else T.c.surface)
            .then(if (selected) Modifier.border(1.dp, T.c.accent.copy(alpha = 0.6f), shape) else Modifier)
            .then(if (onClick != null && enabled) Modifier.focusRing(shape).clickable { Haptics.tick(ctx); onClick() } else Modifier)
            .padding(start = if (icon != null) 8.dp else 14.dp, end = 12.dp, top = 7.dp, bottom = 7.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            IconDisc(icon, tint)
            Spacer(Modifier.width(9.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = T.t.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = titleColor, maxLines = maxTitleLines, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrEmpty()) Text(sub, style = T.t.tiny, color = subColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(6.dp))
            Text(trailing, style = T.t.tiny, color = T.c.muted, maxLines = 1)
        }
        if (trailingIcon != null) {
            Spacer(Modifier.width(4.dp))
            Icon(trailingIcon, null, Modifier.size(14.dp), tint = if (selected) T.c.accent else T.c.faint)
        }
    }
}

/**
 * A row for what a stray touch must not do (a list is scrolled with the same finger): the first tap asks, right in the
 * row, and only a second one within a few seconds does it. [ask] takes the small line's place, or the title's when the
 * row has none, so the row keeps its height.
 */
@Composable
fun ConfirmItem(
    title: String,
    ask: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    sub: String? = null,
    trailingIcon: ImageVector? = null,
    tint: Color = T.c.accent,
    titleColor: Color = T.c.text,
    selected: Boolean = false,
    onConfirm: () -> Unit,
) {
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(asking) { if (asking) { delay(3500); asking = false } }
    val inSub = !sub.isNullOrEmpty()
    Item(
        if (asking && !inSub) ask else title, modifier, icon = icon, sub = if (asking && inSub) ask else sub,
        trailingIcon = trailingIcon, tint = tint, titleColor = if (asking && !inSub) T.c.yellow else titleColor,
        subColor = if (asking) T.c.yellow else T.c.muted, selected = selected,
    ) { if (asking) { asking = false; onConfirm() } else asking = true }
}

/**
 * Asks again and again, [ms] apart, for as long as the page is really looked at: not with the screen dark or the watch
 * face over it, where a page left open went on asking the PC every few seconds. Asks at once on coming back. [ask] says
 * whether to go on; [first] = false for a page that has just asked by itself.
 */
@Composable
fun AskWhileSeen(ms: Long, vararg keys: Any?, first: Boolean = true, ask: suspend () -> Boolean) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val now by rememberUpdatedState(ask)
    LaunchedEffect(*keys) {
        var skip = !first
        var going = true
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (going) {
                if (skip) skip = false else going = now()
                delay(ms)
            }
        }
    }
}

/**
 * Whether the watch's own swipe back asks the page first, so that it closes a menu laid over the page (a BackHandler).
 * Before Android 16 the swipe takes the whole page away: there, such a menu needs a row of its own to close it.
 */
val swipeClosesMenus: Boolean = android.os.Build.VERSION.SDK_INT >= 36

@Composable
fun Toggle(title: String, checked: Boolean, modifier: Modifier = Modifier, icon: ImageVector? = null, sub: String? = null, onChange: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    Row(
        modifier.fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(24.dp)).background(T.c.surface)
            .clickable { Haptics.click(ctx); onChange(!checked) }.padding(start = if (icon != null) 8.dp else 14.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            IconDisc(icon, T.c.accent)
            Spacer(Modifier.width(9.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = T.t.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!sub.isNullOrEmpty()) Text(sub, style = T.t.tiny, color = T.c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(6.dp))
        val x by animateFloatAsState(if (checked) 1f else 0f, tween(160), label = "toggle")
        Box(Modifier.size(30.dp, 18.dp).clip(CircleShape).background(if (checked) T.c.accent else T.c.line)) {
            Box(Modifier.padding(2.dp).size(14.dp).graphicsLayer { translationX = x * 12.dp.toPx() }.clip(CircleShape).background(if (checked) T.c.onAccent else T.c.muted))
        }
    }
}

@Composable
fun Tag(text: String, color: Color = T.c.muted, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Text(
        text, style = T.t.tiny, color = color, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.14f))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 6.dp, vertical = 1.5.dp),
    )
}

/** What the foot of the dial leaves free below a button there: a hair at the edge, or the rim's ring and the same hair above it. */
val FOOT_GAP = 4.dp
val FOOT_GAP_RIM = 7.dp

/**
 * The foot of a round dial, as a shape in a box as wide as the dial that ends where the dial ends: below, an arc with the
 * dial's own middle, [gap] inside its edge all along; above, a straight line at [top] from the dial's lowest point; the two
 * meet in round corners. The lower it is, the narrower, so one that grows comes up out of the rim.
 */
internal class DialFoot(private val gap: Dp, private val top: Dp, private val corner: Dp = 11.dp) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density): androidx.compose.ui.graphics.Outline {
        val foot = with(density) { dialFoot(size.width / 2f, gap.toPx(), top.toPx(), corner.toPx()) }
        val cx = size.width / 2f
        val cy = size.height - size.width / 2f
        fun around(x: Float, y: Float, r: Float) = androidx.compose.ui.geometry.Rect(x - r, y - r, x + r, y + r)
        return androidx.compose.ui.graphics.Outline.Generic(androidx.compose.ui.graphics.Path().apply {
            // Clockwise from the left end of the straight line. Angles from 3 o'clock, as the canvas counts them.
            moveTo(cx - foot.x, cy + foot.y - foot.corner)
            lineTo(cx + foot.x, cy + foot.y - foot.corner)
            arcTo(around(cx + foot.x, cy + foot.y, foot.corner), -90f, 180f - foot.half, false)
            arcTo(around(cx, cy, foot.radius), 90f - foot.half, 2 * foot.half, false)
            arcTo(around(cx - foot.x, cy + foot.y, foot.corner), 90f + foot.half, 180f - foot.half, false)
            close()
        })
    }
}

/** [DialFoot] in numbers, from the middle of the dial: its lower arc ([radius], [half] degrees to each side of 6 o'clock) and the middles of its round corners (±[x], [y]). */
internal class Foot(val radius: Float, val corner: Float, val half: Float, val x: Float, val y: Float)

internal fun dialFoot(dial: Float, gap: Float, top: Float, corner: Float): Foot {
    val radius = dial - gap
    val height = (top - gap).coerceAtLeast(0f)
    val round = minOf(corner, height * 0.36f)       // never more than half its height: a low one keeps its shape
    val y = radius - height + round
    val half = kotlin.math.acos((y / (radius - round)).coerceIn(-1f, 1f))
    return Foot(radius, round, Math.toDegrees(half.toDouble()).toFloat(), (radius - round) * kotlin.math.sin(half), y)
}

/**
 * A screen's main action: the foot of the dial itself is the button. Its lower edge runs along the dial at one distance,
 * so it belongs to the watch and leaves the width there is to its word (a capsule floated on the curve with its ends in
 * the air; 2026-12-24, the user: 做成贴合手表弧度). It comes up out of the rim when it is wanted (at the end of a list),
 * goes back into it when not, and gives towards the rim under a finger. [overRim]: the ring at the edge stays free.
 */
@Composable
fun BoxScope.FloatingAction(
    label: String,
    icon: ImageVector?,
    visible: Boolean = true,
    enabled: Boolean = true,
    container: Color = T.c.accent,
    content: Color = T.c.onAccent,
    overRim: Boolean = false,
    onClick: () -> Unit,
) {
    val ctx = LocalContext.current
    val up by animateFloatAsState(
        if (visible) 1f else 0f,
        // Quick away, so nothing hangs over what is being scrolled to; a little life on the way in.
        if (visible) androidx.compose.animation.core.spring(dampingRatio = 0.72f, stiffness = 420f) else tween(150), label = "up",
    )
    val shown by remember { derivedStateOf { up > 0.01f } }
    if (!shown && !visible) return
    // Reply turning into Stop (and back) changes colour and words smoothly, never in one blink.
    val fg by androidx.compose.animation.animateColorAsState(if (enabled) content else T.c.muted, tween(260), label = "fg")
    val bg by androidx.compose.animation.animateColorAsState(if (enabled) container else T.c.surfaceHi, tween(260), label = "bg")
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val down by animateFloatAsState(if (pressed && enabled) 1f else 0f, androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 900f), label = "down")
    val gap = if (overRim) FOOT_GAP_RIM else FOOT_GAP
    val room = remember { DialFoot(0.dp, FOOT_TOP + 5.dp) }
    Box(
        // The finger's room goes to the very edge of the dial and a little above the button, and nowhere else: the text beside it scrolls.
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(FOOT_TOP + 5.dp).clip(room)
            .combinedClickable(interactionSource = source, indication = null, enabled = enabled && visible, role = androidx.compose.ui.semantics.Role.Button) { Haptics.click(ctx); onClick() }
            .drawWithCache {
                val top = gap + (FOOT_TOP - gap) * up - 2.5.dp * down
                val outline = DialFoot(gap, top).createOutline(size, layoutDirection, this)
                val from = size.height - top.toPx()
                val lit = androidx.compose.ui.graphics.lerp(bg, Color.White, 0.07f + 0.09f * down)
                val fill = Brush.verticalGradient(listOf(lit, bg), startY = from, endY = from + 16.dp.toPx())
                onDrawBehind { drawOutline(outline, fill, alpha = (up * 3f).coerceIn(0f, 1f)) }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        androidx.compose.animation.AnimatedContent(
            label to icon, label = "action", contentAlignment = Alignment.Center,
            // The words come once there is a button to stand on, and stay in the middle of it as it grows.
            modifier = Modifier.padding(bottom = gap).height(FOOT_TOP - gap).graphicsLayer {
                alpha = ((up - 0.5f) / 0.4f).coerceIn(0f, 1f)
                val s = (0.6f + 0.4f * up) * (1f - 0.04f * down)
                scaleX = s; scaleY = s
                translationY = (1f - up) * (FOOT_TOP - gap).toPx() / 2f + down * 1.2.dp.toPx()
            },
            transitionSpec = {
                (androidx.compose.animation.fadeIn(tween(200, 60)) + androidx.compose.animation.scaleIn(tween(200, 60), initialScale = 0.85f))
                    .togetherWith(androidx.compose.animation.fadeOut(tween(120))).using(null)
            },
        ) { (text, ic) ->
            // A hair above the middle: the arc takes from the lower half, so that is where the middle looks to be.
            Row(Modifier.fillMaxHeight().widthIn(max = FOOT_WORDS).padding(bottom = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                if (ic != null) {
                    Icon(ic, null, Modifier.size(15.dp), tint = fg)
                    if (text.isNotEmpty()) Spacer(Modifier.width(5.dp))
                }
                if (text.isNotEmpty()) Text(text, style = T.t.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun RoundAction(icon: ImageVector, modifier: Modifier = Modifier, size: Dp = 40.dp, container: Color = T.c.surfaceHi, tint: Color = T.c.text, label: String? = null, description: String? = label, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(size).clip(CircleShape).background(container).focusRing(CircleShape).clickable(onClickLabel = description) { Haptics.tick(ctx); onClick() },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, description, Modifier.size(size * 0.48f), tint = tint) }
        if (label != null) {
            Spacer(Modifier.height(2.dp))
            Text(label, style = T.t.tiny, color = T.c.muted, maxLines = 1)
        }
    }
}

@Composable
fun Dots(color: Color = T.c.accent, modifier: Modifier = Modifier) {
    val turn = rememberTurn(900)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            Box(Modifier.size(5.dp).graphicsLayer { alpha = 1f - kotlin.math.abs(((turn() * 3f - i + 3f) % 3f) - 1f).coerceIn(0f, 1f) * 0.75f }.clip(CircleShape).background(color))
        }
    }
}

@Composable
fun Centered(icon: ImageVector? = null, title: String, sub: String? = null, busy: Boolean = false, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxSize().background(T.c.bg).padding(horizontal = 26.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(26.dp), tint = T.c.accent)
            Spacer(Modifier.height(6.dp))
        }
        Text(title, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center)
        if (!sub.isNullOrEmpty()) {
            Spacer(Modifier.height(3.dp))
            Text(sub, style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center)
        }
        if (busy) {
            Spacer(Modifier.height(9.dp))
            Dots()
        }
        if (action != null && onAction != null) {
            Spacer(Modifier.height(9.dp))
            PillButton(action, onClick = onAction)
        }
    }
}

@Composable
fun PillButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, primary: Boolean = true, color: Color? = null, compact: Boolean = false, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val bg = color ?: if (primary) T.c.accent else T.c.surfaceHi
    val fg = if (color != null) Color(0xFF0B0B0E) else if (primary) T.c.onAccent else T.c.text
    Row(
        modifier.heightIn(min = if (compact) 32.dp else 36.dp).clip(CircleShape).background(bg).clickable { Haptics.click(ctx); onClick() }
            .padding(horizontal = if (compact) 13.dp else 16.dp, vertical = if (compact) 5.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), tint = fg)
            Spacer(Modifier.width(5.dp))
        }
        Text(text, style = T.t.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = fg, maxLines = 1)
    }
}

/** A short message that floats above everything for a moment. */
@Composable
fun ToastHost(message: String?, onDone: () -> Unit) {
    if (message == null) return
    LaunchedEffect(message) {
        delay(2600)
        onDone()
    }
    Box(Modifier.fillMaxSize().padding(bottom = 30.dp, start = 30.dp, end = 30.dp), contentAlignment = Alignment.BottomCenter) {
        Text(
            message, style = T.t.small, color = T.c.text, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(T.c.surfaceHi).border(1.dp, T.c.line, RoundedCornerShape(16.dp))
                .clickable(remember { MutableInteractionSource() }, null) { onDone() }.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

/** "1 window", "3 windows": a count and the thing counted, in the only two shapes English has. */
fun many(n: Int, one: String, more: String = one + "s"): String = "$n ${if (n == 1) one else more}"

// ---------------------------------------------------------------- text input

/**
 * What a text box's answer means for the caller: the text to hand it, or null when nothing changes (a back-out,
 * or nothing typed in a box that cannot use "nothing"). `raw` keeps the spaces and line breaks as entered.
 */
fun textEntered(confirmed: Boolean, text: String?, raw: Boolean, empty: Boolean): String? {
    if (!confirmed || text == null) return null
    val value = if (raw) text else text.trim()
    return if (empty || value.isNotEmpty()) value else null
}

/**
 * Opens the watch's own input sheet (dictation or keyboard) and returns the text. A watch has no room for an
 * inline keyboard.
 *
 * `empty = true` for a box whose empty value is an answer of its own — a draft the writer cleared, a filter they
 * emptied: it gets "" and acts on it. Left false for a box that starts something (a page to jump to, a search to
 * run, text to send), where nothing typed means nothing done. A back-out never calls back either way.
 *
 * `live = true` for a box whose answer only sets a value, so hearing it twice changes nothing (the message being
 * written, a filter): it takes the words the moment the keyboard starts to close (TextEntryLive), and the answer
 * after it says the same or brings the late word. Never for a box that starts something: that would start it twice.
 */
@Composable
fun rememberTextInput(raw: Boolean = false, empty: Boolean = false, live: Boolean = false, onText: (String) -> Unit): (label: String, initial: String?) -> Unit {
    var pending by remember { mutableStateOf(onText) }
    pending = onText
    // The opening now in progress, for the words handed over early (0: none).
    val liveId = remember { longArrayOf(0L) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { io.ocwatch.app.TextEntryLive.forget(liveId[0]) } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        io.ocwatch.app.TextEntryLive.forget(liveId[0]); liveId[0] = 0L
        textEntered(result.resultCode == android.app.Activity.RESULT_OK,
            result.data?.getStringExtra(io.ocwatch.app.TextEntryActivity.EXTRA_TEXT), raw, empty)?.let { pending(it) }
    }
    val context = LocalContext.current
    val accent = T.c.accent.toArgb()
    // Straight to the keyboard (which has its own voice key); no separate microphone that may not work.
    return { label, initial ->
        val intent = Intent(context, io.ocwatch.app.TextEntryActivity::class.java)
            .putExtra(io.ocwatch.app.TextEntryActivity.EXTRA_LABEL, label)
            .putExtra(io.ocwatch.app.TextEntryActivity.EXTRA_INITIAL, initial ?: "")
            .putExtra(io.ocwatch.app.TextEntryActivity.EXTRA_ACCENT, accent)
            .putExtra(io.ocwatch.app.TextEntryActivity.EXTRA_RAW, raw)
        io.ocwatch.app.TextEntryLive.forget(liveId[0]); liveId[0] = 0L
        if (live) {
            liveId[0] = io.ocwatch.app.TextEntryLive.expect { text -> textEntered(true, text, raw, empty)?.let { pending(it) } }
            intent.putExtra(io.ocwatch.app.TextEntryActivity.EXTRA_LIVE, liveId[0])
        }
        runCatching { launcher.launch(intent) }.onFailure { io.ocwatch.app.TextEntryLive.forget(liveId[0]); liveId[0] = 0L }
    }
}

fun relativeTime(ms: Long, now: Long = System.currentTimeMillis()): String {
    if (ms <= 0) return ""
    val s = (now - ms) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86400 -> "${s / 3600} h ago"
        s < 86400 * 30 -> "${s / 86400} d ago"
        else -> java.text.SimpleDateFormat("MMM d", java.util.Locale.ENGLISH).format(java.util.Date(ms))
    }
}

fun compactNumber(n: Long): String = when {
    n >= 1_000_000_000 -> String.format("%.1fB", n / 1e9)
    n >= 1_000_000 -> String.format("%.1fM", n / 1e6)
    n >= 1_000 -> String.format("%.1fk", n / 1e3)
    else -> n.toString()
}

fun shortPath(path: String, home: String = "/home/"): String {
    if (path.isEmpty()) return ""
    val p = path.replace(re("^/home/[^/]+"), "~")
    val parts = p.split('/')
    return if (parts.size <= 3) p else "…/" + parts.takeLast(2).joinToString("/")
}

/** Where a controller or keyboard is: an accent ring round the focused item (touch never focuses, so it never shows). */
@Composable
fun Modifier.focusRing(shape: androidx.compose.ui.graphics.Shape): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this.onFocusChanged { focused = it.isFocused }.then(if (focused) Modifier.border(2.dp, T.c.accent, shape) else Modifier)
}

// --------------------------------------------------------------------- turning to scroll

/**
 * Turning along the rim scrolls (as the video app's circle seeks): a finger that starts on the outer ring of the dial
 * and sets off along it (round, not in or out) is a turn from its first move, before the list would take it: clockwise
 * scrolls down, the other way up, by the angle turned (one turn ≈ 1.6 screens), with a tick every 20° and a fling when
 * it is still moving as it lifts (where it is shows on the list's own position mark, nothing extra on the rim). Anything else (a drag inwards, from anywhere
 * else, or that sets off across the ring) is the list's ordinary scroll from the start, never taken over halfway; the
 * left-edge strip stays the system's way back.
 */
@Composable
fun Modifier.turnToScroll(state: androidx.compose.foundation.gestures.ScrollableState): Modifier {
    val view = androidx.compose.ui.platform.LocalView.current
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val fling = androidx.compose.foundation.gestures.ScrollableDefaults.flingBehavior()
    return this
        .pointerInput(state) {
            val ring = 28.dp.toPx(); val backStrip = 24.dp.toPx(); val dead = 22.dp.toPx()
            val slop = viewConfiguration.touchSlop * 0.75f      // decided before the list's own slop lets it start
            val tickAt = Math.toRadians(20.0).toFloat()
            val Initial = androidx.compose.ui.input.pointer.PointerEventPass.Initial
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = Initial)
                val c = Offset(size.width / 2f, size.height / 2f)
                val radius = minOf(size.width, size.height) / 2f
                val out = down.position - c
                if (out.getDistance() < radius - ring || down.position.x < backStrip) return@awaitEachGesture
                // Held from the window's swipe-to-dismiss (which would take a turn's first sideways move) only until it is
                // known whether this is a turn; a gesture that is not one gives it back at once.
                view.parent?.requestDisallowInterceptTouchEvent(true)
                fun letGo() = view.parent?.requestDisallowInterceptTouchEvent(false)
                // Its first move: round the dial (tangential, at least ~66° off the radius) is a turn; else the list's.
                while (true) {
                    val ev = awaitPointerEvent(Initial)
                    val ch = ev.changes.firstOrNull { it.id == down.id }
                    if (ch == null || !ch.pressed || ev.changes.count { it.pressed } > 1 || ch.isConsumed) { letGo(); return@awaitEachGesture }
                    val moved = ch.position - down.position
                    val dist = moved.getDistance()
                    if (dist < slop) continue
                    val across = kotlin.math.abs(moved.x * out.x + moved.y * out.y) / (dist * out.getDistance())
                    if (across > 0.4f) { letGo(); return@awaitEachGesture }
                    break
                }
                fun angleOf(p: Offset) = kotlin.math.atan2(p.y - c.y, p.x - c.x)      // grows clockwise (y points down)
                val pxPerTurn = size.height * 1.6f
                var last = angleOf(down.position)
                var sweep = 0f; var nextTick = tickAt
                Haptics.tick(ctx)
                // The turn is one user scroll of the list for its whole length (the list says it is scrolling, so the
                // conversation's follow-the-end sees the wearer reading up, and an automatic scroll cannot cut in), ending
                // in its fling.
                val deltas = kotlinx.coroutines.channels.Channel<Float>(kotlinx.coroutines.channels.Channel.UNLIMITED)
                val flingAt = kotlinx.coroutines.CompletableDeferred<Float>()
                scope.launch {
                    state.scroll(androidx.compose.foundation.MutatePriority.UserInput) {
                        for (px in deltas) scrollBy(px)
                        val v = flingAt.await()
                        if (kotlin.math.abs(v) > 300f) with(fling) { performFling(v) }
                    }
                }
                val recent = ArrayDeque<Pair<Long, Float>>()        // (time, pixels scrolled) of the last moments: the fling's speed
                var event = currentEvent
                while (true) {
                    val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    event.changes.forEach { it.consume() }
                    if ((ch.position - c).getDistance() >= dead) {          // near the centre the angle is noise
                        val a = angleOf(ch.position)
                        var d = a - last
                        if (d > Math.PI) d -= (2 * Math.PI).toFloat() else if (d < -Math.PI) d += (2 * Math.PI).toFloat()
                        last = a
                        sweep += d
                        val px = d / (2 * Math.PI).toFloat() * pxPerTurn
                        if (px != 0f) {         // only real movement counts for the fling (another finger's touch is none)
                            deltas.trySend(px)
                            recent.addLast(ch.uptimeMillis to px)
                            while (recent.size > 1 && ch.uptimeMillis - recent.first().first > 90) recent.removeFirst()
                        }
                        if (kotlin.math.abs(sweep) >= nextTick) { Haptics.tick(ctx); nextTick += tickAt }
                    } else last = angleOf(ch.position)
                    event = try { awaitPointerEvent(Initial) } catch (e: kotlinx.coroutines.CancellationException) { deltas.close(); flingAt.complete(0f); throw e }
                }
                // A fling only from a turn still moving when the finger lifts (a pause first: it just stops there).
                val liftedAt = event.changes.firstOrNull { it.id == down.id }?.uptimeMillis ?: 0L
                val lastAt = recent.lastOrNull()?.first ?: 0L
                val span = lastAt - (recent.firstOrNull()?.first ?: 0L)
                val speed = if (span > 10 && liftedAt - lastAt < 60) recent.sumOf { it.second.toDouble() }.toFloat() * 1000f / span else 0f
                deltas.close(); flingAt.complete(speed)
            }
        }
}

// ------------------------------------------------------------------- touch and motion

/** A card's answer to a finger: it sinks a little while pressed and springs back, so a tap is felt as well as seen. */
class Press(val source: androidx.compose.foundation.interaction.MutableInteractionSource, val scale: androidx.compose.runtime.State<Float>)

@Composable
fun rememberPress(depth: Float = 0.965f): Press {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale = androidx.compose.animation.core.animateFloatAsState(
        if (pressed) depth else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 700f),
        label = "press",
    )
    return remember(source) { Press(source, scale) }
}

/** Put before the card's clip and background, so the whole card sinks, not only what is in it. */
fun Modifier.pressScale(p: Press): Modifier = graphicsLayer { val s = p.scale.value; scaleX = s; scaleY = s }

/** A tap (and a hold) that drives [p]; the theme's ripple still shows. */
@Composable
fun Modifier.pressClick(p: Press, enabled: Boolean = true, onLongClick: (() -> Unit)? = null, onClick: () -> Unit): Modifier =
    combinedClickable(
        interactionSource = p.source, indication = androidx.compose.foundation.LocalIndication.current,
        enabled = enabled, onClick = onClick, onLongClick = onLongClick,
    )

/** For a button smaller than the finger's room round it: the room takes the tap and shows nothing itself ([pressGlow] does). */
fun Modifier.pressRoom(p: Press, onClick: () -> Unit): Modifier = combinedClickable(interactionSource = p.source, indication = null, onClick = onClick)

/** The highlight of a tap on [p], on this shape. Put after the button's clip. */
@Composable
fun Modifier.pressGlow(p: Press): Modifier = indication(p.source, androidx.compose.foundation.LocalIndication.current)

/** Work going on: a short arc going round. Quieter than dots for a row that is one of many. */
@Composable
fun Spinner(color: Color = T.c.accent, modifier: Modifier = Modifier, size: Dp = 11.dp) {
    val turn = rememberTurn(900)
    androidx.compose.foundation.Canvas(modifier.size(size)) {
        val w = 1.6.dp.toPx()
        drawArc(color.copy(alpha = 0.18f), 0f, 360f, false, topLeft = Offset(w / 2, w / 2), size = Size(this.size.width - w, this.size.height - w), style = Stroke(w))
        drawArc(color, turn() * 360f - 90f, 100f, false, topLeft = Offset(w / 2, w / 2), size = Size(this.size.width - w, this.size.height - w), style = Stroke(w, cap = StrokeCap.Round))
    }
}
