package io.ocwatch.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first

/*
 * A thought in the conversation is one quiet row of a fixed height, live or done: a mark, "Thinking" and how long,
 * and one line saying what it is about. It never opens by itself and never grows, so the conversation around it
 * stands still while the model thinks and when it stops (2026-12-04, the user: every thought opened by itself,
 * kept redrawing and pushed the dial a long way). A tap opens the whole thought on a page of its own.
 */

/** A heading a model writes over a step of its thinking: `**Checking the scroll**`, `### Plan`. */
private val HEADING = Regex("""^\s*(?:#{1,6}\s+(.+?)\s*#*|\*\*(.+?)\*\*\s*:?|__(.+?)__\s*:?)\s*$""")

private fun headingOf(line: String): String? =
    HEADING.matchEntire(line)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.let { clean(it) }?.ifEmpty { null }

/** Plain words for one line on the dial: no Markdown marks, no runs of spaces. */
private fun clean(s: String): String =
    s.replace(Regex("""[*_`#>]+"""), "").replace(Regex("""\s+"""), " ").trim()

/** The sentences of the text; with [complete], only finished ones (the half-written last one is left out). */
internal fun sentences(text: String, complete: Boolean): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    fun cut() { clean(cur.toString()).takeIf { it.isNotEmpty() }?.let { out.add(it) }; cur.setLength(0) }
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '\n') { cut(); i++; continue }
        cur.append(ch)
        val next = text.getOrNull(i + 1)
        // "3.5" or "e.g.x" is no end; a full stop before a space or the end of a line is, and a CJK one always.
        if (ch in "。！？" || (ch in ".!?" && (next == null || next.isWhitespace()))) {
            // An end that is the very last thing streamed so far may still be "..." or "?!" growing.
            if (next != null || !complete) cut()
        }
        i++
    }
    if (!complete) cut()
    return out
}

/**
 * What a thought is about, in one line. The newest heading the model wrote, while it thinks and after; without
 * headings, the newest whole sentence while it thinks (never the half-written one, which would change on every
 * word) and its first sentence once it is done. Empty while there is nothing whole to say yet.
 */
internal fun thoughtTopic(text: String, done: Boolean): String {
    // A thought can run to many thousands of characters and this runs as it streams: the newest part is enough.
    val src = if (!done && text.length > 6000) text.takeLast(6000).substringAfter('\n') else text
    // While streaming, the last line is still being written: a heading only counts once its line is finished.
    val lines = src.split('\n').let { if (!done && !src.endsWith('\n')) it.dropLast(1) else it }
    for (l in lines.asReversed()) headingOf(l)?.let { return it.take(90) }
    val s = sentences(src, complete = !done)
    return (if (done) s.firstOrNull() else s.lastOrNull()).orEmpty().take(90)
}

/** "8 s", "1 m 12 s". */
internal fun spanText(ms: Long): String {
    val s = ms / 1000
    return if (s < 60) "$s s" else "${s / 60} m ${s % 60} s"
}

/** How long the thought has gone on (live) or went on (done); 0 when that is not known. */
@Composable
private fun thoughtMs(part: Part): Long {
    val live = !part.done
    val now by produceState(System.currentTimeMillis(), live) {
        while (live) { value = System.currentTimeMillis(); delay(1000) }
    }
    return when {
        part.started <= 0 -> 0L
        live -> (now - part.started).coerceAtLeast(0)
        part.ended > part.started -> part.ended - part.started
        else -> 0L
    }
}

/** The thought mark; it breathes while the model is thinking, in place, so nothing around it moves. */
@Composable
private fun ThoughtMark(live: Boolean, size: Int = 14) {
    if (live) {
        val t = rememberInfiniteTransition(label = "thinking")
        val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "breath")
        Icon(Ic.Thought, null, Modifier.size(size.dp).graphicsLayer { alpha = a }, tint = T.c.purple)
    } else Icon(Ic.Thought, null, Modifier.size(size.dp), tint = T.c.purple.copy(alpha = 0.7f))
}

@Composable
internal fun ThinkRow(part: Part, onOpen: () -> Unit) {
    val live = !part.done
    // Worked out on every streamed word, but the row is drawn again only when the line itself changes.
    val topic by remember(part) { derivedStateOf { thoughtTopic(part.text, part.done) } }
    val ms = thoughtMs(part)
    val press = rememberPress()
    Row(
        Modifier.fillMaxWidth().pressScale(press).clip(RoundedCornerShape(14.dp)).background(T.c.surface).pressClick(press, onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThoughtMark(live)
        Spacer(Modifier.width(7.dp))
        // Always two lines, the second kept even when there is nothing to say yet: the height never changes.
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (live) "Thinking" else "Thought", style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.purple, maxLines = 1)
                if (ms >= 1000) {
                    Spacer(Modifier.width(5.dp))
                    Text(spanText(ms), style = T.t.tiny, color = T.c.faint, maxLines = 1)
                }
            }
            Crossfade(topic, label = "topic") { s ->
                Text(s.ifEmpty { if (live) "…" else " " }, style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(4.dp))
        Icon(Ic.Forward, "Read the thought", Modifier.size(13.dp), tint = T.c.faint)
    }
}

/** The thought by where it sits in its message, so the page keeps up when the transcript is fetched again. */
class ThoughtArgs(val t: Transcript, val msgId: String, val index: Int, val part: Part)

/** How often a thought being written is laid out again on its page: often enough to read along, no flicker. */
private const val THOUGHT_PAGE_MS = 400L

@Composable
fun ThoughtScreen(args: ThoughtArgs) {
    val part by remember(args) {
        derivedStateOf { args.t.find(args.msgId)?.parts?.getOrNull(args.index)?.takeIf { it.kind == "reasoning" } ?: args.part }
    }
    val live = !part.done
    val text by produceState(part.text, part) {
        snapshotFlow { part.text }.conflate().collect { value = it; delay(THOUGHT_PAGE_MS) }
    }
    val blocks = remember(text) { markdownBlocks(text.trim()) }
    val ms = thoughtMs(part)
    val state = rememberTransformingLazyColumnState()
    // Links in the thought are read from the conversation's own folder, as in the conversation.
    val base = LocalApp.current.store.session(args.t.sessionId)?.directory?.ifEmpty { null }
    // A live thought opens at its newest words and follows them while the wearer stays at the end; any move
    // back up stops that until they come to rest at the end again. A finished one opens at its start.
    // Saveable, like the conversation's own: coming back from a code block or a table opened from here keeps
    // where the wearer was and whether they had stopped following.
    var follow by rememberSaveable { mutableStateOf(live) }
    var placed by rememberSaveable { mutableStateOf(false) }
    fun atEnd() = state.layoutInfo.visibleItems.any { it.key == "end" }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.lastScrolledBackward }.collect { (scrolling, back) ->
            if (scrolling && back) follow = false
            if (!scrolling && atEnd()) follow = true
        }
    }
    // Opening a live thought: to its newest words once the list has been laid out (before that it has no end).
    LaunchedEffect(Unit) {
        if (placed) return@LaunchedEffect
        placed = true
        if (!live) return@LaunchedEffect
        snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
        runCatching { state.scrollToItem(state.layoutInfo.totalItemsCount - 1) }
    }
    LaunchedEffect(blocks.size, text.length) {
        // Not gated on the thought being live: its last words can be laid out just after it is marked done.
        if (follow && !state.isScrollInProgress && !atEnd()) runCatching { state.animateScrollToItem(state.layoutInfo.totalItemsCount - 1) }
    }
    LinksIn(base) {
    ListScreen(state = state) { ctx ->
        item(key = "head") {
            Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                ThoughtMark(live, size = 18)
                Heading(if (live) "Thinking" else "Thought", sub = if (ms >= 1000) spanText(ms) else null)
            }
        }
        if (blocks.isEmpty() && !live) item(key = "none") {
            Text("Nothing written", style = T.t.small, color = T.c.faint, modifier = morph(ctx.spec))
        }
        markdownItems("r", blocks, ctx)
        item(key = "end") {
            Column(morph(ctx.spec).fillMaxWidth().padding(top = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (live) Dots(T.c.purple) else Spacer(Modifier.size(1.dp))
            }
        }
    }
    }
}
