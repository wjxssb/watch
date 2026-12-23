package io.ocwatch.app.ui

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.hierarchicalFocusGroup
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import io.ocwatch.app.App
import io.ocwatch.app.Notifier
import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.data.name
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---------------------------------------------------------------- row model

/** What a row's height depends on: when it changes, a height measured before no longer holds. */
private fun rowVersion(r: TRow, open: Boolean, t: Transcript): Any = when (r) {
    is TRow.User -> listOf(r.msg.json, r.msg.parts.map { it.text })
    is TRow.Block -> r.block
    is TRow.Say -> r.part.text
    is TRow.Think -> "think"      // one height, live or done: it never opens in place
    is TRow.Tools -> listOf(open, r.parts.map { listOf(it.name, it.status, it.inputText, it.input, it.content, it.error, it.metadata) })
    is TRow.Helpers -> r.parts.map { listOf(it.status, it.metadata) }
    is TRow.Returned -> r.msg.json
    is TRow.Files -> r.parts.map { it.input }
    // The card changes when it is answered, which is a message of its own arriving after it.
    is TRow.Card -> listOf(r.part.input, r.part.status, t.items.lastOrNull()?.id, t.items.size)
    is TRow.Note -> listOf(r.msg.json, r.msg.type == "shell" &&      // a shell result waiting in the inbox adds its actions
        t.inbox.any { isShellResult(it) && it.path("payload", "metadata", "shellID").text == r.msg.json["shellID"].text })
    is TRow.End -> r.ending
}

/**
 * The rows as the rim counts them, each with what makes its height ([rowVersion]). That holds whole results of tools:
 * it is only made anew, and compared, for the rows of a message that something was said in, not for every row with
 * every word that comes in and every step of a scroll.
 */
internal class RimBook {
    private val made = HashMap<String, RimRow>()

    /** [stamp]: another number whenever [what] may be something else; 0: it is looked at each time. */
    private inline fun row(key: String, stamp: Long, what: () -> Any): RimRow {
        val old = made[key]
        if (old != null && stamp != 0L && old.stamp == stamp) return old
        val now = what()
        return (if (old != null && old.what == now) old else RimRow(key, now).also { made[key] = it }).also { it.stamp = stamp }
    }

    fun read(t: Transcript, rows: List<TRow>, open: Collection<String>, head: List<Any?>, foot: List<Any?>): List<RimRow> {
        val all = ArrayList<RimRow>(rows.size + 2)
        all.add(row("head", 0) { head })
        for (r in rows) {
            val opened = r is TRow.Tools && r.key in open
            // A card and a note go by what else is in the conversation, too.
            val stamp = if (r is TRow.Card || r is TRow.Note) 0L else r.msg.toldAt * 2L + if (opened) 1 else 0
            all.add(row(r.key, stamp) { rowVersion(r, opened, t) })
        }
        all.add(row("foot", 0) { foot })
        if (made.size > all.size * 2 + 16) made.keys.retainAll(all.mapTo(HashSet()) { it.key })
        return all
    }
}

/** Rows of the same thing are equal: the list is made anew whenever anything is said, and only what is new in it is drawn anew. */
sealed class TRow(val key: String) {
    abstract val msg: Msg
    data class User(override val msg: Msg) : TRow("u" + msg.id)
    data class Say(override val msg: Msg, val part: Part, val i: Int) : TRow("t" + msg.id + i)
    data class Block(override val msg: Msg, val block: MdBlock, val i: Int, val n: Int) : TRow("b" + msg.id + i + "-" + n)
    data class Think(override val msg: Msg, val part: Part, val i: Int) : TRow("r" + msg.id + i)
    data class Tools(override val msg: Msg, val parts: List<Part>, val i: Int) : TRow("x" + msg.id + i)
    /** Agents a step sent out and commands it left running in the background: each is a window of the conversation. */
    data class Helpers(override val msg: Msg, val parts: List<Part>, val i: Int) : TRow("h" + msg.id + i)
    /** Files the answer itself carries: pictures, films, recordings, documents. */
    data class Files(override val msg: Msg, val parts: List<Part>, val i: Int) : TRow("f" + msg.id + i)
    /** The card the agent leaves at the end of a turn (`next_step`): a recap, a question, its answers. */
    data class Card(override val msg: Msg, val part: Part) : TRow("c" + msg.id + part.id)
    data class Note(override val msg: Msg) : TRow("n" + msg.id)
    /** An agent or a background command reporting back to the conversation (its result is in its window). */
    data class Returned(override val msg: Msg, val window: String) : TRow("w" + msg.id)
    /** The turn ended without finishing: stopped, failed, or paused until someone looks. One row, however many records say it. */
    data class End(override val msg: Msg, val ending: Ending) : TRow("e" + msg.id)
}

/** Markdown per text part, read on as that part's text grows (it does with every few words that come in). */
private val blockCache = java.util.WeakHashMap<Part, GrowingMarkdown>().also { io.ocwatch.app.Spare.add { it.clear() } }

private fun blocksOf(p: Part): List<MdBlock> = blockCache.getOrPut(p) { GrowingMarkdown() }.read(p.text)

/** What was last made of a message ([rowsOf]), and of what. */
private class MadeRows(val toldAt: Int, val showThinking: Boolean, val verbose: Boolean, val seen: Set<String>?, val rows: List<TRow>)

/**
 * The rows of the conversation.
 * [seen]: the thoughts this screen has shown while they were being written. Such a thought keeps its row once it
 * is done even when the thinking is not shown, so no row ever vanishes from under the wearer's eyes.
 */
internal fun buildRows(t: Transcript, showThinking: Boolean, verbose: Boolean, seen: MutableSet<String>? = null): List<TRow> {
    val rows = ArrayList<TRow>()
    for ((n, m) in t.items.withIndex()) for (r in rowsOf(m, showThinking, verbose, seen)) when {
        r !is TRow.End -> rows.add(r)
        // A pause holds only until the conversation goes on: what came after it is the answer to it.
        r.ending.end == TurnEnd.Paused && m.type == "idle" && t.items.subList(n + 1, t.items.size).any { it.type == "user" || it.type == "assistant" } -> Unit
        else -> addEnd(rows, r)
    }
    return rows
}

/** The rows of one message, kept with it until something is said in it: while an answer comes in, that is one message of a hundred. */
private fun rowsOf(m: Msg, showThinking: Boolean, verbose: Boolean, seen: MutableSet<String>?): List<TRow> {
    val last = m.made as? MadeRows
    val toldAt = m.toldAt
    if (last != null && last.toldAt == toldAt && last.showThinking == showThinking && last.verbose == verbose && last.seen === seen) return last.rows
    val rows = makeRows(m, showThinking, verbose, seen, last?.rows.orEmpty())
    // A row that is as it was is the very one it was, and nothing on it is looked at again.
    if (last != null) for (i in rows.indices) last.rows.getOrNull(i)?.let { if (it == rows[i]) rows[i] = it }
    m.made = MadeRows(toldAt, showThinking, verbose, seen, rows)
    return rows
}

private fun makeRows(m: Msg, showThinking: Boolean, verbose: Boolean, seen: MutableSet<String>?, last: List<TRow>): ArrayList<TRow> {
    val rows = ArrayList<TRow>()
    when (m.type) {
        "user" -> rows.add(TRow.User(m))
        "assistant" -> {
            var i = 0
            val parts = m.parts
            while (i < parts.size) {
                val p = parts[i]
                when (p.kind) {
                    "text" -> if (p.text.isNotBlank()) blocksOf(p).forEachIndexed { k, b ->
                        val old = last.getOrNull(rows.size) as? TRow.Block
                        rows.add(if (old != null && old.block === b && old.i == i && old.n == k) old else TRow.Block(m, b, i, k))
                    } else if (!p.done) rows.add(TRow.Say(m, p, i))
                    "reasoning" -> {
                        val row = TRow.Think(m, p, i)
                        if (!p.done) seen?.add(row.key)
                        if (!p.done || seen?.contains(row.key) == true || (showThinking && p.text.isNotBlank())) rows.add(row)
                    }
                    // Files the answer carries (a picture it made, a recording it took) belong in the
                    // transcript where they were put, not behind a tool line.
                    "file" -> {
                        val start = i
                        val group = ArrayList<Part>()
                        while (i < parts.size && parts[i].kind == "file") { group.add(parts[i]); i++ }
                        i--
                        rows.add(TRow.Files(m, group, start))
                    }
                    "tool" -> {
                        val start = i
                        val group = ArrayList<Part>()
                        while (i < parts.size && parts[i].kind == "tool") { group.add(parts[i]); i++ }
                        i--
                        // The card left at the end of a turn is the card itself, never one more tool line —
                        // unless the call failed, which the card has nothing to say about: a failed one stays
                        // an ordinary tool line, with its error and its details (Codex on #1, round 2).
                        val card = { p: Part -> p.name == NEXT_STEP && p.status != "error" && p.error.isEmpty() }
                        // Agents and background commands are windows, not tool lines: they get rows of their own
                        // (never folded into "n tool calls"), in the order the step made them.
                        var run = ArrayList<Part>()
                        var runHelpers = false
                        var runStart = start
                        fun flush() {
                            if (run.isNotEmpty()) rows.add(if (runHelpers) TRow.Helpers(m, run, runStart) else TRow.Tools(m, run, runStart))
                            run = ArrayList()
                        }
                        for ((k, p) in group.withIndex()) {
                            if (card(p)) continue
                            val h = isHelperPart(p)
                            if (run.isNotEmpty() && h != runHelpers) flush()
                            if (run.isEmpty()) { runHelpers = h; runStart = start + k }
                            run.add(p)
                        }
                        flush()
                        for (p in group) if (card(p)) rows.add(TRow.Card(m, p))
                    }
                }
                i++
            }
            endingOf(m)?.let { rows.add(TRow.End(m, it)) }
        }
        "idle" -> endingOf(m)?.let { rows.add(TRow.End(m, it)) }
        // What OpenCode adds into the model's context ("files changed on disk", a loaded AGENTS.md) is not the
        // conversation: between every pair of tool calls it buried them. The detailed view shows it.
        // An agent sent out in the background, or a command left running, reports back the same way: one quiet
        // line that opens its window (the report itself is for the model; the window has the whole of it).
        "system", "synthetic" -> returnedWindow(m)?.let { rows.add(TRow.Returned(m, it)) } ?: if (verbose) rows.add(TRow.Note(m)) else Unit
        else -> rows.add(TRow.Note(m))
    }
    return rows
}

/**
 * One turn ends once. OpenCode writes the same end down up to three times (the call, the step, the turn), and a restart
 * can add another: said again right after itself, or right after the call that is the reason, it is left out; an end
 * with more to say takes the place of a lesser one.
 */
private fun addEnd(rows: ArrayList<TRow>, r: TRow.End) {
    val m = r.msg
    val e = r.ending
    val last = rows.lastOrNull()
    if (last is TRow.End) {
        val before = last.ending
        if (e.end < before.end || e == before || (e.end == before.end && e.words == "Failed")) return
        if (e.end > before.end || before.words == "Failed") rows.removeAt(rows.lastIndex)
    } else if (last is TRow.Tools) {
        val why = last.parts.mapNotNull { callEnd(it) }
        if (e.end == TurnEnd.Stopped && why.isNotEmpty()) return
        // Written before OpenCode told a refusal from an interruption: a call that was refused never ran, so a pause
        // "to check its effects" has nothing to check (Core 5.227 and earlier; later ones do not pause here).
        if (e.end == TurnEnd.Paused && m.json.path("error", "code").text.isEmpty() && why.any { it.endsTurn } && why.none { it == CallEnd.Stopped }) return
    }
    rows.add(r)
}

/** Files of one tool result shown in the transcript; past these only their number is said. */
private const val TOOL_FILES_SHOWN = 3

// ------------------------------------------------------------------- screen

/** Reading position per conversation; kept in memory and on disk so it outlives navigation and app restarts. */
data class SessionView(
    val follow: Boolean = true,
    val key: String = "",
    val offset: Int = 0,
    val verbose: Boolean = false,
    val expanded: androidx.compose.runtime.snapshots.SnapshotStateList<String> = mutableStateListOf(),
    /** Thoughts shown here while they were written (buildRows' `seen`); outlives going to another page and back. */
    val seenThoughts: MutableSet<String> = HashSet(),
)

object SessionViews {
    private val live = LinkedHashMap<String, SessionView>()
    private const val KEEP = 60

    private fun prefs(ctx: android.content.Context) = ctx.applicationContext.getSharedPreferences("session_views", android.content.Context.MODE_PRIVATE)

    fun get(ctx: android.content.Context, id: String): SessionView = live[id] ?: run {
        val raw = prefs(ctx).getString(id, null)
        val parts = raw?.split('\u0001')
        val v = if (parts != null && parts.size >= 3) SessionView(follow = parts[0] == "1", key = parts[1], offset = parts[2].toIntOrNull() ?: 0, verbose = parts.getOrNull(3) == "1") else SessionView()
        // What stood open while it was read, and the thoughts shown while they were written: without them the rows
        // around the place would not be the ones it was left with.
        parts?.getOrNull(4)?.split('\u0002')?.filterTo(v.expanded) { it.isNotEmpty() }
        parts?.getOrNull(5)?.split('\u0002')?.filterTo(v.seenThoughts) { it.isNotEmpty() }
        v.also { live[id] = it }
    }

    fun put(ctx: android.content.Context, id: String, v: SessionView) {
        live.remove(id); live[id] = v
        while (live.size > KEEP) live.remove(live.keys.first())
        val p = prefs(ctx)
        val e = p.edit().putString(id, listOf(
            if (v.follow) "1" else "0", v.key, v.offset.toString(), if (v.verbose) "1" else "0",
            v.expanded.takeLast(20).joinToString("\u0002"), v.seenThoughts.toList().takeLast(20).joinToString("\u0002"),
        ).joinToString("\u0001"))
        // Forget the oldest conversations so the file stays small.
        val all = p.all.keys
        if (all.size > KEEP) all.filter { it !in live.keys }.take(all.size - KEEP).forEach { e.remove(it) }
        e.apply()
    }
}

/**
 * One conversation. Its windows (see Windows.kt: the agents it sent out, the commands it left in the background) open
 * as a page of their own on top of it ("window"): swiping back is the app's ordinary page swipe (the user,
 * 2026-12-04: a window swiped out by a swipe layer of its own flashed once more after it left; the ordinary way back
 * never did). Opened with an agent's id (a notification, a link), it puts the conversation in place first and that
 * agent's window over it.
 */
@Composable
fun SessionScreen(sessionId: String) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    LaunchedEffect(sessionId) {
        // Opened by id before it was read (a notification, a link): learn whose it is.
        if (store.session(sessionId) == null) store.learn(sessionId)
    }
    val root = store.rootOf(sessionId)
    if (root != sessionId) {
        LaunchedEffect(root) { nav.replace("session", root); nav.go("window", windowArg(root, sessionId)) }
        Box(Modifier.fillMaxSize().background(T.c.bg))
        return
    }
    ConversationPage(root, root)
}

/** A window of a conversation, on its own page: `arg` = "<conversation>|<window key>". */
@Composable
fun WindowScreen(arg: String) {
    val (root, key) = splitWindowArg(arg)
    ConversationPage(root, key)
}

internal fun windowArg(root: String, key: String) = "$root|$key"
internal fun splitWindowArg(arg: String): Pair<String, String> = arg.substringBefore('|') to arg.substringAfter('|', arg.substringBefore('|'))

/** [t] is on the dial: it is read when it has to be, now and after every new connection ([io.ocwatch.app.data.Store.refreshAll]). */
@Composable
internal fun OnDial(t: Transcript) {
    val store = LocalApp.current.store
    DisposableEffect(t) { t.onDial++; onDispose { t.onDial-- } }
    LaunchedEffect(t) { store.loadTranscript(t) }
}

/** The windows of conversation [root], kept current, with what they need read in. */
@Composable
internal fun rememberWindows(root: String): List<Win> {
    val store = LocalApp.current.store
    LaunchedEffect(root) {
        store.loadHelpers(root)
        store.loadJobs(root, store.session(root)?.directory?.ifEmpty { null })
    }
    // Held first, so the windows see the conversation's own calls (its background commands) as they load.
    val rootTranscript = remember(root) { store.transcript(root) }
    OnDial(rootTranscript)
    val wins by remember(root) { derivedStateOf { windowsOf(store, root) } }
    // Background commands named by the conversation whose PC record this watch has not read (ended ones are not
    // in the running list): read each once, so none shows as working only because it is unknown.
    val unknownJobs = wins.filterIsInstance<Win.Job>().filter { !store.shells.containsKey(it.shellId) }
    LaunchedEffect(unknownJobs.map { it.shellId to (store.session(it.sessionId) != null) }) {
        // Each read where it lives, the folder of the session that started it: that session is read first when it
        // is not known yet (this runs again once it is), never a guessed folder whose 404 would say "gone".
        for (j in unknownJobs) {
            val owner = store.session(j.sessionId)
            if (owner != null) store.learnJob(j.shellId, owner.directory.ifEmpty { null }) else store.learn(j.sessionId)
        }
    }
    // Agents the conversation names whose session this watch has not read: read each, for its state and title.
    val unknownAgents = wins.filterIsInstance<Win.Agent>().map { it.id }.filter { store.session(it) == null }
    LaunchedEffect(unknownAgents) { unknownAgents.take(12).forEach { store.learn(it) } }
    return wins
}

/** Window [key] of [root] as it is now; one no longer listed is still what it was (an ended command from its record). */
internal fun resolveWindow(store: io.ocwatch.app.data.Store, wins: List<Win>, root: String, key: String): Win =
    wins.firstOrNull { it.key == key } ?: when {
        key == root -> wins.first()
        key.startsWith(Win.JOB) -> store.shells[key.removePrefix(Win.JOB)]?.let { info ->
            Win.Job(info["id"].text, info.path("metadata", "sessionID").text, info["command"].text, "", info.path("time", "started").long)
        } ?: Win.Job(key.removePrefix(Win.JOB), root, "", "", 0L)
        else -> Win.Agent(key)
    }

/**
 * One page of a conversation: the conversation itself ([key] == [root]), or a window page (an agent or a command;
 * another window is switched to in place there, never by replacing the page, which drew black frames between).
 * The switcher is a sheet over the page, closed by back or by swiping it away.
 */
@Composable
private fun ConversationPage(root: String, key: String) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val wins = rememberWindows(root)
    val atMain = key == root
    var shownKey by rememberSaveable(key) { mutableStateOf(key) }
    val shown = resolveWindow(store, wins, root, shownKey)
    var switcher by rememberSaveable(key) { mutableStateOf(false) }
    val handle = remember(key) { TopHandle() }
    // From the conversation a window opens as a page on top; on a window page another one takes its place in it;
    // the conversation from a window page is the ordinary back.
    val open: (String) -> Unit = { k ->
        switcher = false
        when {
            k == shownKey -> Unit
            k == root -> nav.back()
            atMain -> nav.go("window", windowArg(root, k))
            else -> shownKey = k
        }
    }
    // A window (or the switcher) asked for from the menu, once this conversation is on screen again.
    if (atMain) {
        val asked = WindowRequest.pending
        LaunchedEffect(asked, root) {
            if (asked != null && asked.first == root) {
                WindowRequest.pending = null
                if (asked.second == null) switcher = true else open(asked.second!!)
            }
        }
    }
    BackHandler(enabled = switcher) { switcher = false }
    // It is in front of the wearer: that it ended is not news any more. Left open and only passed on the way to where a
    // notification leads, it was not looked at.
    val context = LocalContext.current
    androidx.lifecycle.compose.LifecycleResumeEffect(root) {
        if (app.pendingRoute.value == null) Notifier.seen(context, root)
        onPauseOrDispose { }
    }
    val dir = store.session(root)?.directory?.ifEmpty { null }
    val rootTitle = store.session(root).name
    androidx.compose.runtime.CompositionLocalProvider(LocalOpenWindow provides open) {
        Box(Modifier.fillMaxSize().background(T.c.bg)) {
            Box(Modifier.fillMaxSize().hierarchicalFocusGroup(active = !switcher)) {
                if (atMain) ConversationBody(root, root, shown, rootTitle, handle) { }
                else androidx.compose.animation.Crossfade(shown, label = "window", animationSpec = tween(220)) { w ->
                    when (w) {
                        is Win.Job -> JobWindow(store, w, rootTitle, dir, handle) { nav.back() }
                        else -> ConversationBody(w.key, root, w, rootTitle, handle) { nav.back() }
                    }
                }
            }
            if (wins.size > 1 && !switcher) WindowHandle(store, wins, shown, handle) { switcher = true }
            androidx.compose.animation.AnimatedVisibility(
                switcher,
                enter = androidx.compose.animation.fadeIn(tween(180)) + androidx.compose.animation.slideInVertically(tween(260)) { -it / 5 },
                exit = androidx.compose.animation.fadeOut(tween(140)) + androidx.compose.animation.slideOutVertically(tween(180)) { -it / 6 },
            ) {
                SwipeAway(onGone = { switcher = false }) {
                    Box(Modifier.hierarchicalFocusGroup(active = true)) { WindowDrawer(store, wins, shown, onClose = { switcher = false }, onPick = { open(it.key) }) }
                }
            }
            // A request from any window of the conversation comes up over whichever window is shown (a script's
            // too): it holds an agent up, and the wearer should not have to find its window first. The shown
            // window's own request first.
            val permission = store.permissions.firstOrNull { it["sessionID"].text == shown.key } ?: store.permissions.firstOrNull { store.rootOf(it["sessionID"].text) == root }
            val form = store.forms.firstOrNull { it["sessionID"].text == shown.key } ?: store.forms.firstOrNull { store.rootOf(it["sessionID"].text) == root }
            if (permission != null) PermissionSheet(permission)
            else if (form != null) FormSheet(form)
        }
    }
}

/**
 * A sheet that a swipe to the right takes away: it follows the finger and, let go past a third of the dial (or
 * flung), slides out and is gone; otherwise it springs back. Every touch on it is its own (nothing reaches the page
 * under it, and the page's own swipe-back does not start). Its own and simple, so it never snaps back for a frame
 * after leaving, as the platform's swipe box did.
 */
@Composable
private fun SwipeAway(onGone: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    var width by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .graphicsLayer { translationX = offset.value; alpha = 1f - (offset.value / width).coerceIn(0f, 1f) * 0.5f }
            .background(T.c.bg.copy(alpha = 0.95f))
            .pointerInput(Unit) {
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dx ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        scope.launch { offset.snapTo((offset.value + dx).coerceAtLeast(0f)) }
                    },
                    onDragCancel = { scope.launch { offset.animateTo(0f) } },
                    onDragEnd = {
                        val v = tracker.calculateVelocity().x
                        tracker.resetTracking()
                        scope.launch {
                            if (offset.value > width / 3 || v > 1200f) {
                                offset.animateTo(width, tween(160))
                                onGone()
                            } else offset.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 500f))
                        }
                    },
                )
            }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final) } },
    ) { content() }
}

@Composable
private fun ConversationBody(sessionId: String, root: String, win: Win, rootTitle: String, handle: TopHandle, onMain: () -> Unit) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val t = remember(sessionId) { store.transcript(sessionId) }
    val info = store.session(sessionId)
    val helper = sessionId != root
    val busy = store.busy.containsKey(sessionId)
    // A request from any window of the conversation comes up in the one on screen: it holds that window's agent up,
    // and the wearer should not have to find the window first.
    val permission = store.permissions.firstOrNull { it["sessionID"].text == sessionId } ?: store.permissions.firstOrNull { store.rootOf(it["sessionID"].text) == root }
    val form = store.forms.firstOrNull { it["sessionID"].text == sessionId } ?: store.forms.firstOrNull { store.rootOf(it["sessionID"].text) == root }
    val look = if (helper) winLook(store, win) else null
    // The card the agent left at the end of its newest answer, while nothing has answered it yet. It is a row of
    // the conversation like any other, never a sheet over it: a wearer who opens the conversation to read it was
    // pushed into a full-screen question and lost the place they were reading (2026-12-04, the user). Only a
    // permission or a form, which hold the agent up until they are answered, take the dial.
    val card = if (busy) null else liveNextStep(t)
    val sheet = permission != null || form != null
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    HandleFollows(handle, state)
    // Where the wearer was reading, kept per conversation: coming back from a link, a file or the terminal,
    // or opening the conversation again later, continues from the same place instead of jumping to the end.
    val view = remember(sessionId) { SessionViews.get(ctx, sessionId) }
    var verbose by remember { mutableStateOf(view.verbose) }
    val expanded = view.expanded

    // Quotes and "ask" go to the conversation, never to one of its agents (again once the conversation is known).
    LaunchedEffect(root) { store.lastSessionId = root }
    OnDial(t)

    // A plain set, not state: it only remembers, it never makes the rows be worked out again. Kept with the
    // reading position, so a thought opened on its own page and finished there is still a row on coming back.
    val seenThoughts = view.seenThoughts
    val rowsNow = remember(t) {
        derivedStateOf {
            val thinking = app.ui.showThinking
            val detailed = verbose
            t.workedOut { buildRows(t, thinking, detailed, seenThoughts) }
        }
    }
    val rows by rowsNow
    /** Which rows there are, whatever they say. (The policy is named: without one, what is worked out from this is worked out again even if it is the same.) */
    val keys by remember(t) { derivedStateOf(structuralEqualityPolicy()) { rowsNow.value.map { it.key } } }

    // Follow the newest content only while the wearer is at the end of the transcript.
    var follow by remember { mutableStateOf(view.follow) }
    // Saveable, so true when this page is returned to from another one: the list then kept its own place.
    var placed by rememberSaveable(sessionId) { mutableStateOf(false) }
    // Opened anew, one read to its end opens at its end. Returned to, it stands where it stood: the list knows, unless
    // the app itself was ended meanwhile; then there was nothing in it yet to have a place, and the noted one is used.
    var restored by remember { mutableStateOf(if (placed) t.loaded else view.follow) }
    /** How many rows there were when the place was found again: only more of them move the view on to the end. */
    val found = remember { intArrayOf(-1) }
    fun saveView() {
        val i = state.anchorItemIndex
        val key = if (i >= 1 && i <= rows.size) rows[i - 1].key else if (i == 0) "head" else "foot"
        SessionViews.put(ctx, sessionId, view.copy(follow = follow, key = key, offset = state.standing()?.second ?: view.offset, verbose = verbose))
    }
    fun find() = when (view.key) {
        "head" -> 0
        "foot" -> rows.size + 1
        else -> rows.indexOfFirst { it.key == view.key }.let { if (it < 0) -1 else it + 1 }
    }
    // Returned to with everything still here: at its place from the first frame on.
    remember(state) { if (placed && t.loaded) find().takeIf { it >= 0 }?.let { state.requestScrollToItem(it, view.offset) } }
    LaunchedEffect(state) { if (restored && placed) find().takeIf { it >= 0 && !state.standsAt(it, view.offset) }?.let { state.stand(it, view.offset) } }
    // The wearer's scrolling decides, never the stream: any move back up (finger or bezel) stops following at
    // once, and following resumes only when they themselves come to rest at the very end. (Judging by "is the
    // last item visible" failed while an answer streams: that item is one long growing block, still on screen
    // after scrolling up, so every new word pulled the view back down.)
    // "At the end" = the footer row (actions, model, context) is on screen. The list itself can still report a
    // few pixels left to scroll there (edge-button padding), which would leave the ↓ button over the Reply button.
    fun atEnd() = state.layoutInfo.visibleItems.any { it.key == "foot" }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.lastScrolledBackward }.collect { (scrolling, back) ->
            if (scrolling && back) follow = false
            // Not before the place has been found again: a list with nothing in it yet is at its end too, and the first
            // new row would then carry the wearer off to the end from the place they had come back to.
            if (!scrolling && restored) {
                if (atEnd()) follow = true
                saveView()
            }
        }
    }
    DisposableEffect(sessionId) { onDispose { if (restored) saveView() } }
    // Out of sight: written down now, for this page may not be left in the ordinary way any more (App.leave).
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { if (restored) saveView() }
    // Opening the conversation again: go back to the row that was being read, fetching older pages if it is in one.
    LaunchedEffect(t.loaded) {
        if (!t.loaded || restored) return@LaunchedEffect
        var idx = find()
        var tries = 0
        while (idx < 0 && view.key.isNotEmpty() && t.olderCursor != null && tries++ < 6) {
            runCatching { store.loadOlder(t) }
            idx = find()
        }
        if (idx >= 0) runCatching { state.stand(idx, view.offset) }
        else { follow = true; runCatching { state.scrollToItem(rows.size + 1) } }
        found[0] = rows.size
        placed = true
        restored = true
    }
    LaunchedEffect(t.loaded, rows.size, restored) {
        if (t.loaded && restored && follow && rows.size != found[0] && !state.isScrollInProgress) {
            found[0] = -1
            runCatching { state.scrollToItem(rows.size + 1) }
        }
        if (restored) placed = true
    }
    LaunchedEffect(t) {
        // conflate, not collectLatest: a paragraph that streams faster than the wait would cancel the wait every
        // time and the view would never follow at all (Codex on #1). Here each turn does its work and then sleeps,
        // and the newest length is waiting when it wakes.
        snapshotFlow { t.items.lastOrNull()?.parts?.lastOrNull()?.let { it.text.length + it.inputText.length } ?: 0 }
            .conflate()
            .collect {
                // Never while a finger or the bezel is moving the list: that would snatch the scroll away. The end
                // is kept in view, not chased: while it is already on screen the view stands still, so a block that
                // grows word by word can be read instead of jumping (2026-12-04, the user).
                if (follow && restored && t.loaded && !state.isScrollInProgress && !atEnd()) {
                    runCatching { state.scrollToItem(state.layoutInfo.totalItemsCount - 1) }
                }
                delay(STREAM_SCROLL_MS)
            }
    }

    /**
     * Earlier messages come in above what is being read, and what is being read stays where it is on the dial: the
     * list held on to its first row (the heading with this button), so the newly loaded messages pushed the row being
     * read far down the screen and the wearer had to find it again (2026-12-07, the user).
     *
     * The list keeps the row at the middle of the dial in place (often the heading here), so the row being read is
     * named as that row, at its place, in the same frame the older rows go in: the first frame drawn with them already
     * has it where it was. (Moving it back after a frame, then by the rest after another, drew the dial with other
     * rows in between: the whole screen flashed, 2026-12-07, the user: 往上展开消息整个屏幕会闪一下.)
     */
    suspend fun loadEarlierInPlace() {
        store.loadOlder(t)
        // Nothing has been drawn since the older rows went in (loadOlder adds them on this thread and returns): the
        // layout is still the one on the dial, with the place of every row the wearer sees.
        val info = state.layoutInfo
        val seen = info.visibleItems.firstOrNull { it.key != "head" && it.key != "foot" } ?: return
        val idx = rows.indexOfFirst { it.key == seen.key }
        if (idx < 0) return
        // The list's offset for a row is from the middle of the dial to the middle of the row.
        state.requestScrollToItem(idx + 1, info.viewportSize.height / 2 - seen.transformedHeight / 2 - seen.offset)
    }

    val title = info.name
    val linkBase = info?.directory?.ifEmpty { null }
    QuoteSource("This conversation")
    LinksIn(linkBase) {
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        ScreenScaffold(
            scrollState = state,
            // Room below the footer for the floating Reply/Stop capsule. The handle at the top takes none.
            contentPadding = PaddingValues(start = 15.dp, end = 15.dp, top = 30.dp, bottom = 46.dp),
            timeText = {},
            scrollIndicator = null,     // the whole rim is the conversation's position instead (RimPosition)
        ) { padding ->
            TransformingLazyColumn(
                state = state, contentPadding = padding, modifier = Modifier.fillMaxSize().turnToScroll(state),
                verticalArrangement = Arrangement.spacedBy(7.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "head") {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (helper) HelperHead(store, win, rootTitle, onMain)
                        else Text(title, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp))
                        val where = shortPath(info?.directory ?: "")
                        if (!helper && where.isNotEmpty() && where != "~") Text(where, style = T.t.tiny, color = T.c.muted, maxLines = 1)
                        if (t.olderCursor != null) {
                            Spacer(Modifier.height(5.dp))
                            PillButton(if (t.loading) "Loading…" else "Earlier messages", primary = false, icon = Ic.Up) { scope.launch { loadEarlierInPlace() } }
                        }
                        if (!t.loaded && t.error.isEmpty()) { Spacer(Modifier.height(8.dp)); Dots() }
                        if (t.error.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(t.error, style = T.t.small, color = T.c.red, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(4.dp))
                            PillButton("Try again", primary = false, icon = Ic.Refresh) { scope.launch { store.loadTranscript(t, force = true) } }
                        }
                    }
                }
                // The list is told which rows there are, and each row looks up what it says: an answer coming in word by
                // word changes one row of hundreds, and the list would count all of them again for it.
                val ids = keys
                val made = Snapshot.withoutReadObservation { rowsNow.value }
                items(ids.size, key = { ids[it] }) { i ->
                    // (Asked in the moment before the list hears of other rows, a place may be another row's already.)
                    val row by remember(ids, i) { derivedStateOf(referentialEqualityPolicy()) { rowsNow.value.getOrNull(i)?.takeIf { it.key == ids[i] } ?: made[i] } }
                    // Every row follows the curve of the dial: it shrinks and fades towards the top and bottom edge
                    // instead of being cut off by it.
                    // A row that arrives while the screen is open fades in where it lands; nothing slides, so a list
                    // that follows a stream never wobbles.
                    Box(Modifier.animateItem(fadeInSpec = tween(280), placementSpec = null, fadeOutSpec = null).then(morph(spec))) {
                    when (val r = row) {
                        is TRow.User ->
                            // In an agent's window its first message is the task it was given, not something the wearer said.
                            if (helper && look != null && r.msg === t.items.firstOrNull { it.type == "user" }) TaskCard(r.msg.json["text"].text, look.tint) { nav.go("message", MessageArgs(sessionId, r.msg)) }
                            else UserBubble(r.msg) { nav.go("message", MessageArgs(sessionId, r.msg)) }
                        is TRow.Block -> MarkdownBlock(r.block, Modifier.padding(horizontal = 6.dp))
                        is TRow.Say -> AssistantText(r.part)
                        is TRow.Think -> ThinkRow(r.part) { nav.go("thought", ThoughtArgs(t, r.msg.id, r.msg.parts.indexOf(r.part).coerceAtLeast(0), r.part)) }
                        is TRow.Tools -> ToolGroup(r, expanded.contains(r.key), onToggle = { if (!expanded.remove(r.key)) expanded.add(r.key) }) { p -> nav.go("tool", p) }
                        is TRow.Helpers -> HelperGroup(r, t.sessionId) { p -> nav.go("tool", p) }
                        is TRow.Files -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (p in r.parts) AttachmentView(remember(p.input) { messageFile(p) }, large = true)
                        }
                        is TRow.Card -> NextStepRow(t, r.msg, r.part)
                        is TRow.Note -> if (r.msg.type == "shell") ShellCard(t, r.msg) { nav.go("note", r.msg) } else NoteRow(r.msg) { nav.go("note", r.msg) }
                        is TRow.Returned -> ReturnedRow(r)
                        is TRow.End -> EndRow(r.ending) { nav.go("note", r.msg) }
                    }
                    }
                }
                item(key = "foot") {
                    if (helper) HelperFooter(t, busy, onMain)
                    else SessionFooter(sessionId, t, busy, onMenu = { nav.go("sessionMenu", sessionId) }, onVerbose = { verbose = !verbose }, verbose = verbose)
                }
            }
        }
        // No title or clock over the conversation: the dial is for the text, the title heads the transcript itself.
        // The rim shows one thing only: where the screen is in the whole conversation (context use is in 选项; that it
        // works shows at the end, by Stop; a question covers the screen).
        TopFade()
        RimFade()
        // The foot of the dial holds one thing at a time: Reply (or Stop, or the way back) once the end of the
        // conversation has cleared its place, the way down to the end while reading further up.
        val clearance = with(androidx.compose.ui.platform.LocalDensity.current) { 38.dp.roundToPx() }
        val footClear by remember(state) {
            derivedStateOf {
                val l = state.layoutInfo
                l.visibleItems.lastOrNull()?.let { it.key == "foot" && it.offset + it.transformedHeight <= l.viewportSize.height - clearance } == true
            }
        }
        val jump = !follow && restored && !atEnd() && !sheet
        val action = footClear && !sheet
        BottomFade(under = if (action) UNDER_ACTION else if (jump) UNDER_ROUND else 0.dp)
        // Each row with what makes its height (so a height measured once stops counting when that changes).
        val rimRows by remember(t) {
            val book = RimBook()
            derivedStateOf {
                val info = store.session(sessionId)
                val now = rows
                val open = expanded.toList()
                val head = listOf(info?.title, info?.directory, t.olderCursor != null, t.loading, t.loaded, t.error)
                val busyNow = store.busy.containsKey(sessionId)
                val engine = store.engine(sessionId)
                val queue = t.queue
                t.workedOut { book.read(t, now, open, head, foot = listOf(busyNow, queue, t.inbox.count { isShellResult(it) }, t.inbox.size, engine)) }
            }
        }
        // Over both fades: the rim is never dimmed at the top or the bottom of the dial.
        RimPosition(state, rimRows, gap = 7.dp, earlier = t.olderCursor != null)
        // Reply (or Stop while it works) appears when the wearer reaches the end, like the edge button did.
        // An agent's window has no Reply: the conversation talks to it. Stop while it works, else back to the main window.
        if (helper) FloatingAction(
            if (busy) "Stop" else "Main", if (busy) Ic.Stop else Ic.Back, visible = action,
            container = if (busy) T.c.red else T.c.surfaceHi, content = if (busy) Color(0xFF2A0B0E) else T.c.text,
        ) { if (busy) store.act("Stop") { store.interrupt(sessionId) } else onMain() }
        else FloatingAction(
            if (busy) "Stop" else "Reply", if (busy) Ic.Stop else Ic.Reply, visible = action,
            container = if (busy) T.c.red else T.c.accent, content = if (busy) Color(0xFF2A0B0E) else T.c.onAccent,
        ) { if (busy) store.act("Stop") { store.interrupt(sessionId) } else nav.go("compose", Drafts.forSession(sessionId)) }
        // Reading further up while new content arrives: one tap back to the latest. It grows in and out of view
        // instead of blinking, and a mark on it says something new (or a question) is waiting below.
        // "New" = the end of the conversation changed since the wearer stopped following: earlier messages loaded
        // above are not new, and words streaming into a paragraph already there are (Codex on #7).
        var tailWhenLeft by remember { mutableStateOf<Any?>(null) }
        // Taken once the conversation is loaded and back at its place: a transcript still empty is no baseline.
        LaunchedEffect(follow, restored, t.loaded) { tailWhenLeft = if (follow || !restored || !t.loaded) null else tailMark(t) }
        val changedBelow by remember(t) { derivedStateOf { tailWhenLeft.let { it != null && tailMark(t) != it } } }
        val newBelow = card != null || changedBelow
        androidx.compose.animation.AnimatedVisibility(
            visible = jump, modifier = Modifier.align(Alignment.BottomCenter),
            enter = androidx.compose.animation.fadeIn(tween(180)) + androidx.compose.animation.scaleIn(tween(220), initialScale = 0.6f),
            exit = androidx.compose.animation.fadeOut(tween(140)) + androidx.compose.animation.scaleOut(tween(160), targetScale = 0.6f),
        ) {
            Box {
                BottomRound(Ic.ArrowDown, if (card != null) "A question below" else if (newBelow) "Something new below" else "To the latest", mark = newBelow) {
                    follow = true
                    scope.launch { runCatching { state.animateScrollToItem(rows.size + 1) } }
                }
            }
        }
    }
    }
}

/** The window a report from a helper belongs to ("job:<shell>" or an agent's session), or null for other inserts. */
internal fun returnedWindow(m: Msg): String? {
    val meta = m.json["metadata"].obj ?: return null
    return when (meta["source"].text) {
        "subagent" -> meta["childID"].text.ifEmpty { null }
        "shell", "shell-watch" -> meta["shellID"].text.ifEmpty { null }?.let { Win.JOB + it }
        else -> null
    }
}

/** A helper reporting back: its mark, what it was, how it ended (or that it went quiet). Tap: its window. */
@Composable
private fun ReturnedRow(r: TRow.Returned) {
    val store = LocalApp.current.store
    val open = LocalOpenWindow.current
    val meta = r.msg.json["metadata"].obj
    val job = r.window.startsWith(Win.JOB)
    val w: Win = if (job) Win.Job(r.window.removePrefix(Win.JOB), "", r.msg.json["description"].text, "", r.msg.created) else Win.Agent(r.window)
    val look = winLook(store, w)
    val stateText = meta["state"].text
    val (word, color) = when {
        meta["source"].text == "shell-watch" -> "Quiet" to T.c.muted
        stateText == "completed" -> "Returned" to T.c.green
        stateText == "cancelled" -> "Stopped" to T.c.muted
        stateText == "error" -> "Failed" to T.c.red
        else -> "Reported" to T.c.muted
    }
    val title = winTitle(store, w)
    val press = rememberPress()
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().pressScale(press).clip(RoundedCornerShape(12.dp))
            .pressClick(press) { Haptics.tick(ctx); open?.invoke(r.window) }.padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(Ic.Reply, null, Modifier.size(11.dp).graphicsLayerFlip(), tint = color)
        Spacer(Modifier.width(4.dp))
        WinAvatar(look, WinState.Done, size = 16.dp, badge = false)
        Spacer(Modifier.width(5.dp))
        Text("$word · ", style = T.t.tiny.copy(fontWeight = FontWeight.Medium), color = color, maxLines = 1)
        Text(if (job) title else "${look.kind} · $title", style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
    }
}

/** The reply arrow turned to point back into the conversation. */
private fun Modifier.graphicsLayerFlip(): Modifier = this.then(Modifier.graphicsLayer { scaleX = -1f })

/** The end of an agent's window: what it is doing now while it works, and the way back to the main window. */
@Composable
private fun HelperFooter(t: Transcript, busy: Boolean, onMain: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        androidx.compose.animation.AnimatedVisibility(
            busy,
            enter = androidx.compose.animation.fadeIn(tween(220)) + androidx.compose.animation.expandVertically(tween(220)),
            exit = androidx.compose.animation.fadeOut(tween(180)) + androidx.compose.animation.shrinkVertically(tween(220)),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LiveStatus(t)
                Spacer(Modifier.height(5.dp))
            }
        }
        // While it works the capsule below is Stop, so the way back is here; once it is done the capsule is the way back.
        if (busy) RoundAction(Ic.Back, size = 36.dp, description = "Main conversation", onClick = onMain)
        Spacer(Modifier.height(8.dp))
    }
}

/** The agents and background commands of one step, as one card: a line each, opening its window. */
@Composable
private fun HelperGroup(row: TRow.Helpers, sessionId: String, onTool: (Part) -> Unit) {
    val store = LocalApp.current.store
    val open = LocalOpenWindow.current
    Column(Modifier.fillMaxWidth().clip(CardShape).background(T.c.surface).animateContentSize(tween(240))) {
        for ((i, p) in row.parts.withIndex()) {
            if (i > 0) Box(Modifier.padding(start = 36.dp).fillMaxWidth().height(1.dp).background(T.c.line.copy(alpha = 0.7f)))
            val agent = agentSessionId(p)
            val shell = backgroundShellId(p)
            val w: Win? = when {
                agent != null -> Win.Agent(agent)
                shell != null -> p.input.obj.let { Win.Job(shell, sessionId, it["command"].text, it["description"].text, p.started) }
                else -> null
            }
            if (w != null && open != null) HelperLine(store, w, grouped = true) { open(w.key) }
            else StartingAgentLine(p) { onTool(p) }
        }
    }
}

/** A subagent call whose agent has not started yet (no session of its own): its task, starting. */
@Composable
private fun StartingAgentLine(p: Part, onClick: () -> Unit) {
    val input = p.input.obj
    val look = agentLook(input["agent"].text)
    val failed = p.status == "error"
    val press = rememberPress(0.98f)
    Row(
        Modifier.fillMaxWidth().pressScale(press).pressClick(press, onClick = onClick).padding(start = 6.dp, end = 9.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WinAvatar(look, if (failed) WinState.Failed else WinState.Working, size = 24.dp)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(input["description"].text.ifEmpty { look.kind }, style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(look.kind + " · " + if (failed) briefCallError(p).ifEmpty { "Failed" } else "Starting", style = T.t.tiny, color = if (failed) T.c.red else T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SessionFooter(sessionId: String, t: Transcript, busy: Boolean, onMenu: () -> Unit, onVerbose: () -> Unit, verbose: Boolean) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // What it is doing right now, and for how long: comes in and goes away smoothly as a turn starts and ends.
        androidx.compose.animation.AnimatedVisibility(
            busy,
            enter = androidx.compose.animation.fadeIn(tween(220)) + androidx.compose.animation.expandVertically(tween(220)),
            exit = androidx.compose.animation.fadeOut(tween(180)) + androidx.compose.animation.shrinkVertically(tween(220)),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LiveStatus(t)
                Spacer(Modifier.height(5.dp))
            }
        }
        val queued = t.inbox.count { !isShellResult(it) }
        val results = t.inbox.size - queued
        if (queued > 0) {
            Tag("Queued $queued", T.c.blue) { nav.go("queue", sessionId) }
            Spacer(Modifier.height(5.dp))
        }
        if (results > 0) {
            Tag("To hand over $results", T.c.cyan) { nav.go("queue", sessionId) }
            Spacer(Modifier.height(5.dp))
        }
        // Shortcuts only for what is not already in reach: Reply/Stop is the edge button, model and the rest live in 选项.
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            RoundAction(Ic.Sliders, size = 36.dp, description = "Options", onClick = onMenu)
            RoundAction(Ic.Windows, size = 36.dp, description = "Workbench") { nav.go("workbench", sessionId) }
            if (busy) RoundAction(Ic.Keyboard, size = 36.dp, description = "Cut in", container = T.c.accentDim, tint = T.c.accent) { nav.go("compose", Drafts.forSession(sessionId)) }
        }
        Spacer(Modifier.height(4.dp))
        val line = store.engine(sessionId).words
        if (line.isNotEmpty()) Text(line, style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(8.dp))
    }
}

/** The end of the conversation as it stands: changes when anything arrives or grows there, not when older pages load. */
internal fun tailMark(t: Transcript): Any = t.items.lastOrNull()?.let { m ->
    // Every part of the newest message: calls run side by side, and an earlier one can finish after a later one starts.
    listOf(m.id, m.json, m.parts.map { listOf(it.text.length, it.inputText.length, it.status, it.done, it.error.length, it.content.size) })
} ?: ""

/** What a turn is doing at this moment, in a word and a mark. */
internal data class Stage(val kind: String, val words: String, val icon: ImageVector?)

internal fun liveStage(t: Transcript): Stage {
    if (t.queue.isNotEmpty()) return Stage("wait", t.queue, Ic.Clock)
    val m = t.items.lastOrNull { it.type == "assistant" || it.type == "user" }
    if (m == null || m.type != "assistant") return Stage("start", "Starting", Ic.Bolt)
    val p = m.parts.lastOrNull { !it.done }
    return when {
        p == null -> Stage("work", "Working", Ic.Bolt)
        p.kind == "reasoning" -> Stage("think", "Thinking", Ic.Thought)
        p.kind == "text" -> Stage("write", "Writing", Ic.Pencil)
        p.kind == "tool" -> Stage("tool", toolDoing(p), toolLook(p).icon)
        else -> Stage("work", "Working", Ic.Bolt)
    }
}

@Composable
private fun LiveStatus(t: Transcript) {
    val stage = liveStage(t)
    // The turn began with the wearer's message; a clock far off (a message from hours ago) says nothing.
    val since = t.items.lastOrNull { it.type == "user" }?.created ?: 0L
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(1000) } }
    val ms = (now - since).takeIf { since > 0 && it in 1000..6 * 3600_000L } ?: 0L
    val tint = if (stage.kind == "think") T.c.purple else T.c.accent
    Row(Modifier.animateContentSize(tween(220)), verticalAlignment = Alignment.CenterVertically) {
        Spinner(tint, size = 12.dp)
        Spacer(Modifier.width(6.dp))
        androidx.compose.animation.Crossfade(stage, label = "stage") { st ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (st.icon != null) {
                    Icon(st.icon, null, Modifier.size(12.dp), tint = if (st.kind == "think") T.c.purple else T.c.accent)
                    Spacer(Modifier.width(4.dp))
                }
                Text(st.words, style = T.t.tiny, color = if (st.kind == "think") T.c.purple else T.c.accent, maxLines = 1)
            }
        }
        if (ms > 0) {
            Spacer(Modifier.width(5.dp))
            Text(spanText(ms), style = T.t.tiny, color = T.c.faint, maxLines = 1)
        }
    }
}

// -------------------------------------------------------------------- rows

/** One file a message carries, however OpenCode stored it: a path on the PC, or bytes inside the message. */
class Attachment(
    val name: String,
    val mime: String,
    val size: Long,
    val kind: FileKind,
    val thumb: String?, // what to draw small
    val zoom: String?, // what to open full size
    val path: String?, // a file on the PC
    val ref: String?, // query for /watch/attachment when the bytes live in the message
) {
    val image: Boolean get() = kind == FileKind.Image
    /** A film or a recording of sound: it is played, not looked at. */
    val media: Boolean get() = kind == FileKind.Video || kind == FileKind.Audio
}

fun attachmentsOf(j: JsonObject): List<Attachment> = j["files"].arr.mapNotNull { it.obj }.map { f ->
    val mime = f["mime"].text
    val src = f.path("source", "uri").text.ifEmpty { f["uri"].text }
    val path = when {
        src.startsWith("file://") -> pcPath(src, null, null) // suffixes off before decoding, as for links
        src.startsWith("/") -> src
        else -> null
    }
    val data = f["data"].text
    val ref = f["ocw"].obj?.let { "session=${it["session"].text}&message=${it["message"].text}&index=${it["index"].long}" }
    val name = f["name"].text.takeIf { it.isNotEmpty() && it != "clipboard" } ?: path?.substringAfterLast('/') ?: ""
    val kind = fileKindOf(listOf(src, path.orEmpty(), name).firstOrNull { it.isNotEmpty() }.orEmpty(), mime)
    val image = kind == FileKind.Image
    val inline = if (data.isNotEmpty() && image) "data:${mime.ifEmpty { "image/png" }};base64,$data" else null
    Attachment(
        name = name.ifEmpty { defaultName(kind) },
        mime = mime,
        size = f["size"].long,
        kind = kind,
        // The bytes kept in the message are what was sent; the original file may have changed since.
        thumb = pictureFor(kind, path, ref?.let { "gw:/watch/attachment?$it&size=420" } ?: inline),
        zoom = if (!image) null else ref?.let { "gw:/watch/attachment?$it&size=1200" } ?: path ?: inline,
        path = path,
        ref = ref,
    )
}

private fun defaultName(kind: FileKind) = when (kind) {
    FileKind.Image -> "Picture"
    FileKind.Video -> "Video"
    FileKind.Audio -> "Sound"
    FileKind.Doc -> "Document"
}

/**
 * The small picture that stands for a file: a picture itself, a frame of a film, the wave of a recording. A film
 * or a recording whose bytes live only inside the message has none until it is saved on the PC.
 */
private fun pictureFor(kind: FileKind, path: String?, inlineOrRef: String?): String? = when (kind) {
    FileKind.Image -> inlineOrRef ?: path
    FileKind.Video, FileKind.Audio -> path?.let { mediaPoster(it) }
    FileKind.Doc -> null
}

/** A file in a tool's result, as an attachment: its bytes may have come along, or wait on the PC (`ocw`). */
fun toolFile(e: JsonElement): Attachment {
    val o = e as? JsonObject ?: JsonObject(emptyMap())
    val uri = o["uri"].text
    val mime = o["mime"].text
    val ref = o["ocw"].obj?.let { r ->
        val call = r["call"].text
        val where = if (call.isNotEmpty()) "call=${pctEncode(call)}" else "part=${r["part"].long}"
        // A file the agent put in its answer is the part itself: it has no item in it (gateway slimMessages).
        val item = if (r["item"] != null) "&item=${r["item"].long}" else ""
        "session=${r["session"].text}&message=${r["message"].text}&$where$item"
    }
    val path = when {
        uri.startsWith("file://") -> pcPath(uri, null, null) // suffixes off before decoding, as for links
        uri.startsWith("/") -> uri
        else -> null
    }
    val name = o["name"].text.ifEmpty { path?.substringAfterLast('/').orEmpty() }
    val kind = fileKindOf(listOf(uri, path.orEmpty(), name).firstOrNull { it.isNotEmpty() }.orEmpty(), mime)
    val direct = uri.takeIf { it.isNotEmpty() && !it.startsWith("file://") }
    return Attachment(
        name = name.ifEmpty { defaultName(kind) },
        mime = mime,
        size = o["size"].long,
        kind = kind,
        thumb = pictureFor(kind, path, ref?.let { "gw:/watch/attachment?$it&size=420" } ?: direct),
        zoom = if (kind != FileKind.Image) null else ref?.let { "gw:/watch/attachment?$it&size=1200" } ?: direct ?: path,
        path = path,
        ref = ref,
    )
}

/** A file of an answer's own (an assistant "file" part), as an attachment. */
fun messageFile(p: Part): Attachment = toolFile(p.input ?: JsonObject(emptyMap()))

/**
 * Opens a file from a message the way it is meant to be met: a picture full screen, a film or a recording in the
 * player, a document page by page, anything else as a file. Bytes that live only inside the message are saved on
 * the PC first, so every one of those ways has a real file to work with.
 */
fun openAttachment(app: App, nav: Nav, a: Attachment) {
    when {
        a.image && a.zoom != null -> nav.go("image", a.zoom)
        // The bytes the message carries come first: the file beside it may have been written again or deleted
        // since, and then the wearer would watch another recording than the one in the conversation (Codex on #1,
        // round 3). A recording that is only a path on the PC is played from there, as before.
        a.media && a.path != null && a.ref == null -> nav.go("media", MediaArgs(a.path, a.name, a.kind))
        a.ref != null -> app.store.act("Open it") {
            val q = a.ref.split('&').associate { it.substringBefore('=') to android.net.Uri.decode(it.substringAfter('=')) }
            val r = app.api.get("/watch/attachment", q + ("save" to "1"))
            val p = r["path"].text
            when {
                p.isEmpty() -> app.store.toast("This one will not open")
                a.media -> { SavedCopies.put(p, a.path); nav.go("media", MediaArgs(p, a.name, a.kind)) }
                else -> { SavedCopies.put(p, a.path); nav.go("open", OpenArgs(p, copyOf = a.path)) }
            }
        }
        a.path != null -> nav.go("open", OpenArgs(a.path))
        else -> app.store.toast("There is nothing in it to open")
    }
}

fun attachmentIcon(a: Attachment): ImageVector = when {
    a.kind == FileKind.Video -> Ic.Play
    a.kind == FileKind.Audio -> Ic.Volume
    a.kind == FileKind.Image -> Ic.Image
    a.mime.contains("pdf") || a.name.endsWith(".pdf", true) -> Ic.Book
    a.mime.contains("sheet") || a.mime.contains("csv") || a.name.endsWith(".xlsx", true) || a.name.endsWith(".csv", true) -> Ic.Chart
    a.mime.contains("zip") || a.name.endsWith(".zip", true) || a.name.endsWith(".tar", true) || a.name.endsWith(".gz", true) -> Ic.Stack
    a.mime.contains("presentation") || a.name.endsWith(".pptx", true) -> Ic.Windows
    a.mime.contains("word") || a.name.endsWith(".docx", true) -> Ic.Book
    a.mime.startsWith("text/") -> Ic.Text
    else -> Ic.File
}

private fun attachmentTint(a: Attachment): androidx.compose.ui.graphics.Color = when (attachmentIcon(a)) {
    Ic.Book -> Color(0xFFE06C75)
    Ic.Chart -> Color(0xFF7FD88F)
    Ic.Stack -> Color(0xFFE5C07B)
    else -> Color(0xFF5C9CF5)
}

/** What the PC says about a recording (how long it runs, how it is shaped), asked once and kept. */
@Composable
private fun rememberMedia(a: Attachment): MediaInfo? {
    val app = LocalApp.current
    val info by produceState<MediaInfo?>(null, a.path, a.kind) {
        if (a.media && a.path != null) value = mediaInfo(app, a.path)
    }
    return info
}

/**
 * A file in a message, shown as what it is: a picture (animated ones animate), a film as a frame of itself with
 * its length and a play key, a recording as its own wave with a play key, anything else as a line that says what
 * it is and how large, opening in the reader the app already has. Long-press puts the file into the next message.
 */
@Composable
fun AttachmentView(a: Attachment, modifier: Modifier = Modifier, large: Boolean = false) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val open = { Haptics.tick(ctx); openAttachment(app, nav, a) }
    val quote = { Haptics.click(ctx); quoteAttachment(app, a) }
    when {
        a.image && a.thumb != null -> RemoteImage(
            a.thumb, modifier.fillMaxWidth().heightIn(max = if (large) 220.dp else 120.dp).clip(RoundedCornerShape(10.dp)),
            size = if (large) 900 else 420, zoomUri = a.zoom, origin = a.path,
        )
        a.kind == FileKind.Video -> {
            val info = rememberMedia(a)
            // As wide as the row and as tall as the film itself, within reason: a card on the dial, not a wall.
            val ratio = if (info != null && info.width > 0 && info.height > 0) (info.width.toFloat() / info.height).coerceIn(0.8f, 2.0f) else 16f / 9f
            Box(
                // A tall card on a round dial needs a little room at the sides, or its corners meet the curve.
                modifier.fillMaxWidth().padding(horizontal = if (large) 5.dp else 0.dp).aspectRatio(ratio)
                    .clip(RoundedCornerShape(12.dp)).background(T.c.surfaceHi)
                    .combinedClickable(onClick = open, onLongClick = quote),
                contentAlignment = Alignment.Center,
            ) {
                if (a.thumb != null) RemoteImage(a.thumb, Modifier.fillMaxSize(), size = if (large) 720 else 480, scale = ContentScale.Crop, interactive = false)
                Box(Modifier.size(40.dp).clip(CircleShape).background(Color(0xB3101014)), contentAlignment = Alignment.Center) {
                    Icon(Ic.Play, "Play", Modifier.size(18.dp).offset(x = 1.dp), tint = Color.White)
                }
                val length = clockOf(info?.seconds ?: 0.0)
                if (length.isNotEmpty()) Text(
                    length, style = T.t.tiny, color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(6.dp))
                        .background(Color(0xB3101014)).padding(horizontal = 5.dp, vertical = 1.dp),
                )
                if (a.thumb == null) Text(
                    a.name, style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
        a.kind == FileKind.Audio -> Row(
            modifier.fillMaxWidth().padding(horizontal = if (large) 5.dp else 0.dp).clip(RoundedCornerShape(12.dp)).background(T.c.surfaceHi)
                .combinedClickable(onClick = open, onLongClick = quote).padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(T.c.accent), contentAlignment = Alignment.Center) {
                Icon(Ic.Play, "Play", Modifier.size(15.dp).offset(x = 1.dp), tint = T.c.onAccent)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(a.name, style = T.t.small, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (a.thumb != null) RemoteImage(a.thumb, Modifier.fillMaxWidth().height(16.dp).padding(top = 2.dp), size = 360, scale = ContentScale.FillBounds, interactive = false)
            }
            val length = clockOf(rememberMedia(a)?.seconds ?: 0.0)
            if (length.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text(length, style = T.t.tiny, color = T.c.muted, maxLines = 1)
            }
        }
        else -> Row(
            // Tap opens it; long-press quotes the whole file into the message being gathered.
            modifier.clip(RoundedCornerShape(12.dp)).background(T.c.bg.copy(alpha = 0.35f))
                .combinedClickable(onClick = open, onLongClick = quote)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(attachmentIcon(a), null, Modifier.size(16.dp), tint = attachmentTint(a))
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f, fill = false)) {
                Text(a.name, style = T.t.small, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(a.mime.substringAfterLast('/').uppercase().takeIf { it.isNotEmpty() && it.length <= 8 }, a.size.takeIf { it > 0 }?.let { compactBytes(it) })
                if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = T.t.tiny, color = T.c.muted, maxLines = 1)
            }
        }
    }
}

fun compactBytes(n: Long): String = when {
    n >= 1 shl 20 -> String.format("%.1f MB", n / 1048576.0)
    n >= 1 shl 10 -> String.format("%.0f KB", n / 1024.0)
    else -> "$n B"
}

@Composable
private fun UserBubble(msg: Msg, onClick: () -> Unit) {
    val j = msg.json
    val links = LocalLinks.current
    val colors = mdColors()
    val press = rememberPress()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(
            Modifier.widthIn(max = 168.dp).pressScale(press).clip(RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp)).background(T.c.accentDim.copy(alpha = 0.7f))
                .pressClick(press, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            // A long instruction is folded: the transcript is for reading the answer; tap to see all of it.
            // Links and file paths in it open like links in the answer.
            // Quoted passages show as small cards above the wearer's own words.
            val (quotes, text) = remember(j) { splitQuotes(j["text"].text) }
            QuotesChip(quotes, Modifier.padding(bottom = 4.dp))
            if (text.isNotBlank()) {
                val styled = remember(text, colors) { linkifiedText(text, colors) { links(it) } }
                LinkedText(styled, style = T.t.body, color = T.c.text, maxLines = 7, overflow = TextOverflow.Ellipsis)
            }
            for (a in remember(j) { attachmentsOf(j) }) AttachmentView(a, Modifier.padding(top = 4.dp))
            for (a in j["agents"].arr) Tag("@" + a["name"].text, T.c.purple, Modifier.padding(top = 3.dp))
            for (s in j["skills"].arr) Tag("/" + s["id"].text.ifEmpty { s["name"].text }, T.c.cyan, Modifier.padding(top = 3.dp))
        }
    }
}

@Composable
private fun AssistantText(part: Part) {
    Column(Modifier.fillMaxWidth()) {
        if (part.text.isEmpty() && !part.done) Dots(modifier = Modifier.padding(vertical = 4.dp))
        else Markdown(part.text)
    }
}

/** How often the view follows a stream at most: four times a second is enough to keep the end in sight. */
private const val STREAM_SCROLL_MS = 250L

/** The file or page a tool call worked on, if it names one. */
fun toolTarget(p: Part): String? {
    val input = p.input.obj ?: return null
    for (k in listOf("filePath", "file_path", "path", "file", "url")) {
        val v = input[k]
        if (v is JsonPrimitive && v.isString && v.content.isNotBlank()) return v.content
    }
    return null
}

data class ToolLook(val icon: ImageVector, val label: String, val detail: String)

fun toolLook(p: Part): ToolLook {
    val input = p.input.obj
    fun arg(vararg keys: String): String {
        for (k in keys) {
            val v = input?.get(k)
            if (v is JsonPrimitive && v.content.isNotBlank()) return v.content
        }
        return ""
    }
    val n = p.name
    val file = arg("filePath", "file_path", "path", "file").let { fileName(it) }
    return when {
        n == "shell" || n == "bash" -> ToolLook(Ic.Terminal, arg("description").ifEmpty { commandTitle(arg("command")) }, "")
        n == "read" -> ToolLook(Ic.File, "Read", file)
        n == "write" -> ToolLook(Ic.Pencil, "Wrote", file)
        n == "edit" || n == "multiedit" -> ToolLook(Ic.Pencil, "Edited", file)
        n == "patch" || n == "apply_patch" -> ToolLook(Ic.Diff, "Patch", file.ifEmpty { arg("description") })
        n == "glob" -> ToolLook(Ic.Search, "Found files", arg("pattern"))
        n == "grep" -> ToolLook(Ic.Search, "Search", arg("pattern", "query"))
        n == "webfetch" -> ToolLook(Ic.Globe, "Fetched", siteOf(arg("url")))
        n == "websearch" -> ToolLook(Ic.Globe, "Searched", arg("query"))
        n == "task" || n == "subagent" -> ToolLook(Ic.Agent, "Subagents", arg("description", "prompt", "agent"))
        n == "execute" -> ToolLook(Ic.Bolt, "Ran", arg("description", "title").ifEmpty { "a script" })
        n == "question" -> ToolLook(Ic.Form, "Asked", arg("title", "question"))
        n == "next_step" -> ToolLook(Ic.Forward, "Next", arg("title", "summary"))
        n == "skill" -> ToolLook(Ic.Book, "Skills", arg("name", "skill"))
        n == "review" -> ToolLook(Ic.Eye, "Review", arg("title", "description"))
        n.startsWith("todo") -> ToolLook(Ic.Check, "To do", "")
        n.startsWith("trace_") -> ToolLook(Ic.Target, "Trace", n.removePrefix("trace_"))
        n.startsWith("kernel_") -> ToolLook(Ic.Stack, "Kernel", n.removePrefix("kernel_"))
        n.startsWith("engineering_memory") -> ToolLook(Ic.Book, "Memory", arg("query", "text"))
        n.startsWith("deep-research") -> ToolLook(Ic.Globe, "Deep research", arg("query", "topic", "question"))
        n.startsWith("supertask") || n.startsWith("supervisor") -> ToolLook(Ic.Stack, "Task", n.substringAfter('_'))
        else -> ToolLook(
            Ic.Wrench, n.replace('_', ' '),
            arg("description", "title", "query", "name").let { plain(it) }.ifEmpty { file }.ifEmpty { arg("url").let { if (it.isEmpty()) "" else siteOf(it) } }.ifEmpty { arg("command").let { if (it.isEmpty()) "" else commandTitle(it) } },
        )
    }
}

/** A call still going, said as it happens ("Reading", not "Read"); a finished one keeps its [toolLook] label. */
fun toolDoing(p: Part): String {
    val n = p.name
    return when {
        n == "shell" || n == "bash" || n == "execute" -> "Running"
        n == "read" -> "Reading"
        n == "write" -> "Writing"
        n == "edit" || n == "multiedit" -> "Editing"
        n == "patch" || n == "apply_patch" -> "Patching"
        n == "glob" -> "Finding files"
        n == "grep" || n == "websearch" -> "Searching"
        n == "webfetch" -> "Fetching"
        n == "task" || n == "subagent" -> "Subagent working"
        n == "question" -> "Asking"
        n == "review" -> "Reviewing"
        n.startsWith("engineering_memory") -> "Recalling"
        n.startsWith("deep-research") -> "Researching"
        else -> toolLook(p).label
    }
}

/** Several calls of one step as one line: what they were by mark and number, the one going on now by its words. A tap opens the list. */
@Composable
private fun ToolGroup(row: TRow.Tools, open: Boolean, onToggle: () -> Unit, onOpen: (Part) -> Unit) {
    val parts = row.parts
    if (parts.size == 1) {
        ToolLine(parts[0]) { onOpen(parts[0]) }
        return
    }
    val press = rememberPress()
    // The calls of one step are one card, a line between each: they read as one piece of work, not a pile of pills.
    Column(Modifier.fillMaxWidth().clip(CardShape).background(T.c.surface).animateContentSize(tween(240))) {
        val now = parts.lastOrNull { !it.done }
        val ends = parts.mapNotNull { callEnd(it) }
        val failed = ends.count { it == CallEnd.Failed }
        val said = many(parts.size, "tool call") + (if (failed > 0) ", $failed failed" else "") + if (open) ". Fold" else ". Show them"
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp).pressScale(press).semantics(mergeDescendants = true) { contentDescription = said }
                .pressClick(press, onClick = onToggle).padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (now != null && !open) {
                val look = toolLook(now)
                Icon(look.icon, null, Modifier.size(14.dp), tint = T.c.accent)
                Spacer(Modifier.width(7.dp))
                Text(callWords(now, look), style = T.t.small, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                Text("${parts.indexOf(now) + 1}/${parts.size}", style = T.t.tiny, color = T.c.faint, maxLines = 1)
                Spacer(Modifier.width(5.dp))
                Spinner(T.c.accent)
            } else {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    val kinds = parts.groupingBy { toolLook(it).icon }.eachCount().entries.sortedByDescending { it.value }
                    for ((ic, n) in kinds.take(4)) Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(ic, null, Modifier.size(14.dp), tint = T.c.muted)
                        if (n > 1) { Spacer(Modifier.width(3.dp)); Text("$n", style = T.t.tiny, color = T.c.muted, maxLines = 1) }
                    }
                }
                // What did not go through, each by its mark: refused is not failed.
                for ((end, n) in ends.groupingBy { if (it.endsTurn) CallEnd.NotApproved else it }.eachCount()) {
                    Spacer(Modifier.width(6.dp))
                    Icon(endIcon(end), null, Modifier.size(12.dp), tint = endTint(end))
                    if (n > 1) { Spacer(Modifier.width(2.dp)); Text("$n", style = T.t.tiny, color = endTint(end), maxLines = 1) }
                }
                Spacer(Modifier.width(6.dp))
                Icon(if (open) Ic.Up else Ic.Down, null, Modifier.size(12.dp), tint = T.c.faint)
            }
        }
        if (open) for (p in parts) {
            Box(Modifier.padding(start = 32.dp).fillMaxWidth().height(1.dp).background(T.c.line.copy(alpha = 0.7f)))
            ToolLine(p, grouped = true) { onOpen(p) }
        } else {
            // Pictures and recordings are what the wearer asked for as often as not: a short step's are shown folded too.
            val files = if (parts.size > TOOL_FILES_SHOWN) emptyList() else parts.flatMap { p -> p.content.filter { it["type"].text == "file" } }
            if (files.isNotEmpty()) Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                for (f in files.take(TOOL_FILES_SHOWN)) AttachmentView(remember(f) { toolFile(f) })
                if (files.size > TOOL_FILES_SHOWN) Text(many(files.size - TOOL_FILES_SHOWN, "more file"), style = T.t.tiny, color = T.c.faint)
            }
        }
    }
}

internal fun endIcon(e: CallEnd): ImageVector = when (e) {
    CallEnd.NotApproved -> Ic.Block
    CallEnd.Dismissed -> Ic.Close
    CallEnd.NoAnswer -> Ic.Clock
    CallEnd.Stopped -> Ic.Stop
    CallEnd.Failed -> Ic.Warn
}

/** Only a fault has a colour, and a quiet one: a refusal or a stop is something somebody chose. */
@Composable
internal fun endTint(e: CallEnd): Color = if (e == CallEnd.Failed) T.c.red.copy(alpha = 0.8f) else T.c.muted

/** A call in its own words: "Read main.kt", "git status"; while it goes on, what it is doing ("Reading main.kt"). */
private fun callWords(p: Part, look: ToolLook): String {
    val shell = p.name == "shell" || p.name == "bash"
    return listOf(if (p.done || shell) look.label else toolDoing(p), look.detail.replace('\n', ' ')).filter { it.isNotEmpty() }.joinToString(" ")
}

@Composable
internal fun ToolLine(p: Part, grouped: Boolean = false, onClick: () -> Unit) {
    val nav = LocalNav.current
    val look = toolLook(p)
    val end = callEnd(p)
    // Working and done each have their colour; a call that finishes changes colour, it does not blink.
    val color by animateColorAsState(when { end != null -> endTint(end); p.done -> T.c.muted; else -> T.c.accent }, tween(300), label = "tool")
    // A tool that worked on a file or a page: long-press quotes that file or page itself.
    val quote = LocalLinkQuote.current
    val target = toolTarget(p)
    val ctx = LocalContext.current
    val press = rememberPress(if (grouped) 0.98f else 0.965f)
    Column(
        Modifier.fillMaxWidth().pressScale(press)
            .then(if (grouped) Modifier else Modifier.clip(CardShape).background(T.c.surface))
            .pressClick(
                press,
                // An explainer the tool drew opens as the explainer itself, not as the tool's raw output.
                onLongClick = if (quote != null && target != null) ({ Haptics.click(ctx); quote(target) }) else null,
            ) { explainerOfTool(p)?.let { nav.go("explainer", it) } ?: onClick() }
            .heightIn(min = 32.dp).padding(horizontal = 11.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(look.icon, null, Modifier.size(14.dp), tint = color)
            Spacer(Modifier.width(7.dp))
            Text(callWords(p, look), style = T.t.small, color = if (end != null) T.c.muted else T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (end != null) { Spacer(Modifier.width(6.dp)); Icon(endIcon(end), end.words, Modifier.size(12.dp), tint = endTint(end)) }
            if (!p.done) { Spacer(Modifier.width(6.dp)); Spinner(T.c.accent) }
        }
        // Everything the tool brought back: pictures as pictures, films and recordings playable, the rest as
        // a line that opens it. Past a handful only their number is said, so one call cannot fill the dial.
        val files = remember(p.content) { p.content.filter { it["type"].text == "file" }.map { toolFile(it) } }
        for (f in files.take(TOOL_FILES_SHOWN)) AttachmentView(f, Modifier.padding(top = 5.dp))
        if (files.size > TOOL_FILES_SHOWN) Text(
            many(files.size - TOOL_FILES_SHOWN, "more file"), style = T.t.tiny, color = T.c.faint,
            modifier = Modifier.padding(start = 21.dp, top = 3.dp),
        )
        // How it ended, in a few words; the call's own page has the whole record.
        val why = if (end == CallEnd.Failed) remember(p.error, p.metadata) { briefCallError(p) } else end?.words.orEmpty()
        if (why.isNotEmpty()) Text(why, style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 21.dp))
    }
}

/** The end of a turn that did not finish: a mark and a few words, never the record of it (that is a tap away). */
@Composable
private fun EndRow(e: Ending, onClick: () -> Unit) {
    val (icon, tint) = when (e.end) {
        TurnEnd.Stopped -> Ic.Stop to T.c.faint
        TurnEnd.Failed -> Ic.Warn to T.c.red.copy(alpha = 0.8f)
        TurnEnd.Paused -> Ic.Pause to T.c.yellow
    }
    val press = rememberPress()
    Row(
        Modifier.fillMaxWidth().pressScale(press).clip(CardShape).pressClick(press, onClick = onClick).padding(horizontal = 14.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(12.dp), tint = tint)
        Spacer(Modifier.width(6.dp))
        Text(e.words, style = T.t.tiny, color = if (e.end == TurnEnd.Stopped) T.c.faint else T.c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A command output that OpenCode keeps in the session's inbox, to hand to the AI with the next message. */
fun isShellResult(item: JsonObject): Boolean = item.path("payload", "metadata", "source").text == "shell"

/**
 * A command run in command mode: what ran, whether it is still running or how it ended, the last lines of its
 * output, and, while its result waits to be handed to the AI, the two choices about that.
 */
@Composable
private fun ShellCard(t: Transcript, msg: Msg, onOpen: () -> Unit) {
    val app = LocalApp.current
    val store = app.store
    val ctx = LocalContext.current
    val j = msg.json
    val status = j["status"].text
    val running = status == "running" || status == "started" || status.isEmpty() && j["exit"] is JsonNull
    val exit = j["exit"].long
    val ok = !running && exit == 0L
    val out = j.path("output", "output").text.trimEnd()
    val tail = remember(out) { out.lines().takeLast(6).joinToString("\n") }
    val pending = t.inbox.firstOrNull { isShellResult(it) && it.path("payload", "metadata", "shellID").text == j["shellID"].text }
    val press = rememberPress()
    // One line until it is opened; opened, the command itself and the end of what it printed. A tap there: all of it.
    var open by rememberSaveable(msg.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().pressScale(press).clip(CardShape).background(T.c.surface).pressClick(press) { open = !open }
            .heightIn(min = 32.dp).padding(horizontal = 11.dp, vertical = 6.dp).animateContentSize(tween(240)),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Terminal, null, Modifier.size(14.dp), tint = T.c.cyan)
            Spacer(Modifier.width(7.dp))
            Text(remember(j) { commandTitle(j["command"].text) }, style = T.t.small, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(5.dp))
            androidx.compose.animation.Crossfade(if (running) 0 else if (ok) 1 else 2, label = "shell") { st ->
                when (st) {
                    0 -> Spinner(T.c.cyan, size = 12.dp)
                    1 -> Icon(Ic.Check, "Done", Modifier.size(12.dp), tint = T.c.green)
                    else -> Icon(Ic.Warn, "Ended with $exit", Modifier.size(12.dp), tint = endTint(CallEnd.Failed))
                }
            }
        }
        if (open) Text(
            "$ " + j["command"].text + if (tail.isNotEmpty()) "\n$tail" else if (!running) "\n(no output)" else "",
            style = T.t.monoSmall, color = T.c.muted, maxLines = 9, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 5.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(T.c.bg).clickable(onClick = onOpen).padding(horizontal = 7.dp, vertical = 5.dp),
        )
        if (pending != null) {
            Text("The result goes to the AI with your next message", style = T.t.tiny, color = T.c.faint, modifier = Modifier.padding(top = 5.dp))
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val id = pending["id"].text
                Row(
                    Modifier.clip(RoundedCornerShape(14.dp)).background(T.c.accentDim).clickable {
                        Haptics.click(ctx)
                        store.act("Give it to the AI") {
                            store.api.post("/api/session/${t.sessionId}/inbox/$id/now")
                            t.inbox.removeAll { it["id"].text == id }
                            store.toast("Given to the AI")
                        }
                    }.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ic.Send, null, Modifier.size(12.dp), tint = T.c.accent)
                    Spacer(Modifier.width(4.dp))
                    Text("Give it to the AI now", style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.accent)
                }
                Text(
                    "Keep it from the AI", style = T.t.tiny, color = T.c.muted,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(T.c.surfaceHi).clickable {
                        Haptics.tick(ctx)
                        store.act("Undo") {
                            store.api.delete("/api/session/${t.sessionId}/inbox/$id")
                            t.inbox.removeAll { it["id"].text == id }
                        }
                    }.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun NoteRow(msg: Msg, onClick: () -> Unit) {
    val j = msg.json
    val (icon, text, color) = when (msg.type) {
        "model-switched" -> Triple(Ic.Model, "Model → " + j.path("model", "id").text + j.path("model", "variant").text.let { if (it.isEmpty()) "" else " · $it" }, T.c.muted)
        "agent-switched" -> Triple(Ic.Agent, "Agent → " + j["agent"].text, T.c.muted)
        "location-switched" -> Triple(Ic.Folder, "Folder → " + shortPath(j.path("location", "directory").text), T.c.muted)
        "context-compressed" -> Triple(Ic.Compact, "The context was compacted" + j["contextTokens"].long.let { if (it > 0) " · ${compactNumber(it)}" else "" }, T.c.muted)
        "compaction" -> Triple(Ic.Compact, when (j["status"].text) { "running" -> "Compacting the context…"; "failed" -> "Compacting failed"; else -> "The context is compacted" }, T.c.muted)
        "shell" -> Triple(Ic.Terminal, commandTitle(j["command"].text), T.c.cyan)
        "synthetic" -> Triple(Ic.Info, j["description"].text.ifEmpty { "System insert" }, T.c.faint)
        "skill" -> Triple(Ic.Book, "Skill " + j["name"].text, T.c.cyan)
        "system" -> Triple(Ic.Info, j["description"].text.ifEmpty { j.path("metadata", "notice").text.ifEmpty { "System message" } }, T.c.faint)
        else -> Triple(Ic.Info, msg.type, T.c.faint)
    }
    val press = rememberPress()
    Row(
        Modifier.fillMaxWidth().pressScale(press).clip(RoundedCornerShape(12.dp)).pressClick(press, onClick = onClick).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(12.dp), tint = color)
        Spacer(Modifier.width(5.dp))
        Text(text, style = T.t.tiny, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The readable first line of an error; a JSON error gives its message (or reason, or code) instead of braces. */
fun errorLine(text: String, max: Int = 160): String {
    val t = text.trim()
    if (t.startsWith("{")) runCatching {
        val o = io.ocwatch.app.net.LenientJson.parseToJsonElement(t) as JsonObject
        for (k in listOf("message", "error", "reason", "detail", "refused", "code")) {
            val v = o[k]
            val s = (v as? JsonPrimitive)?.content ?: (v as? JsonObject)?.let { it["message"].text }
            if (!s.isNullOrBlank()) return s.lineSequence().first().take(max)
        }
    }
    return t.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(max)
}

/**
 * An error in the conversation, kept quiet: one line with a small mark, the first line of the message only.
 * Tap to read it whole (and tap again to fold it). Full details stay available on the message or tool page.
 */
@Composable
fun ErrorCard(text: String, full: Boolean = false) {
    var open by remember(text) { mutableStateOf(full) }
    val first = remember(text) { errorLine(text) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(T.c.red.copy(alpha = 0.08f))
            .clickable { open = !open }.padding(horizontal = 8.dp, vertical = 4.dp).animateContentSize(tween(220)),
        verticalAlignment = if (open) Alignment.Top else Alignment.CenterVertically,
    ) {
        Icon(Ic.Warn, null, Modifier.padding(top = if (open) 2.dp else 0.dp).size(11.dp), tint = T.c.red.copy(alpha = 0.85f))
        Spacer(Modifier.width(5.dp))
        Text(
            if (open) text.trim() else first, style = T.t.tiny, color = T.c.red.copy(alpha = 0.85f),
            maxLines = if (open) 12 else 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

// ------------------------------------------------------------------ images

fun isImageUri(uri: String, mime: String = ""): Boolean {
    if (mime.startsWith("image/")) return true
    if (uri.startsWith("data:image/")) return true
    val p = uri.substringBefore('?').lowercase()
    return p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".webp") || p.endsWith(".gif") || p.endsWith(".bmp")
}

/**
 * A picture as loaded: its still (the first frame of an animation) and, for a GIF or animated WebP, the encoded
 * bytes each view plays from (drawables are never cached: every view decodes and drops its own).
 */
class Picture(val still: ImageBitmap, val animation: ByteArray?)

/** Decoded pictures, bounded by memory rather than count: a document page is far larger than a thumbnail. */
private val imageCache = object : LruCache<String, Picture>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Picture): Int = value.still.width * value.still.height * 4 + (value.animation?.size ?: 0)
}.also { io.ocwatch.app.Spare.add { it.evictAll() } }

/** Long edge an animation is played at: each frame is decoded live at this size, so it stays near the dial's. */
private const val ANIMATION_EDGE = 480
/** Larger encoded animations are shown still (the gateway sends at most 1.5 MB; an inline one is under 400 KB). */
private const val ANIMATION_MAX_BYTES = 3_000_000

/** A GIF (one frame or many: ImageDecoder tells), or a WebP whose VP8X header marks it animated / carries ANIM. */
fun isAnimatedImage(b: ByteArray): Boolean {
    fun s(at: Int) = if (b.size >= at + 4) String(b, at, 4, Charsets.ISO_8859_1) else ""
    if (s(0) == "GIF8") return true
    return s(0) == "RIFF" && s(8) == "WEBP" && s(12) == "VP8X" && b.size > 20 && ((b[20].toInt() and 0x02) != 0 || s(30) == "ANIM")
}

suspend fun loadImage(app: App, uri: String, size: Int = 420): ImageBitmap? = loadPicture(app, uri, size)?.still

suspend fun loadPicture(app: App, uri: String, size: Int = 420): Picture? =
    try { loadPictureOrThrow(app, uri, size) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }

/** [loadImage], telling why it failed (an [io.ocwatch.app.net.ApiException] carries the HTTP status). */
suspend fun loadImageOrThrow(app: App, uri: String, size: Int = 420): ImageBitmap? = loadPictureOrThrow(app, uri, size)?.still

suspend fun loadPictureOrThrow(app: App, uri: String, size: Int = 420): Picture? = withContext(Dispatchers.IO) {
    // Long URIs (inline pictures) are keyed by a SHA-256 of the whole URI: distinct URIs never share a bitmap.
    val key = if (uri.length > 200) "sha256:" + sha256Hex(uri) else uri
    imageCache.get("$key@$size")?.let { return@withContext it }
    val bytes: ByteArray? = run {
        when {
            uri.startsWith("data:") -> {
                val raw = Base64.decode(uri.substringAfter("base64,", ""), Base64.DEFAULT)
                // Large screenshots are downscaled on the PC: cheaper than decoding megapixels on the watch.
                if (raw.size > 400_000) app.api.postBytes("/watch/thumb", raw, mapOf("size" to size.toString())) else raw
            }
            // A picture the gateway serves directly, e.g. a workbench page: "gw:/watch/wb/page?..."
            uri.startsWith("gw:") -> app.api.bytes(uri.removePrefix("gw:"))
            uri.startsWith("file://") || uri.startsWith("/") -> app.api.bytes("/watch/thumb", mapOf("path" to uri.removePrefix("file://"), "size" to size.toString()))
            else -> null
        }
    }
    val bmp = bytes?.let {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(it, 0, it.size, opts)
        // No larger than asked for: a picture carried in the message itself may be up to twice that, four times the memory.
        val edge = maxOf(opts.outWidth, opts.outHeight)
        var sample = 1
        while (edge / (sample * 2) >= size) sample *= 2
        BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            if (edge / sample > size) { inScaled = true; inDensity = edge / sample; inTargetDensity = size }
        })
    }?.asImageBitmap() ?: return@withContext null
    val pic = Picture(bmp, bytes.takeIf { it.size <= ANIMATION_MAX_BYTES && isAnimatedImage(it) })
    imageCache.put("$key@$size", pic)
    pic
}

/** An animation decoded at no more than [size] (and [ANIMATION_EDGE]) on its long edge; null for a single frame. */
private fun decodeAnimation(bytes: ByteArray, size: Int): AnimatedImageDrawable? {
    val edge = minOf(size, ANIMATION_EDGE)
    val d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val w = info.size.width
        val h = info.size.height
        val scale = edge.toFloat() / maxOf(w, h, 1)
        if (scale < 1f) decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
    }
    return d as? AnimatedImageDrawable
}

/** Draws an [AnimatedImageDrawable] in Compose: each frame it announces redraws the painter. */
private class AnimationPainter(private val d: AnimatedImageDrawable) : Painter() {
    private var frame by mutableIntStateOf(0)
    private val main = Handler(Looper.getMainLooper())
    // Held here: a drawable keeps its callback only weakly.
    private val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) { frame++ }
        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) { main.postAtTime(what, `when`) }
        override fun unscheduleDrawable(who: Drawable, what: Runnable) { main.removeCallbacks(what) }
    }
    override val intrinsicSize: Size get() = Size(d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
    fun start() { d.callback = callback; d.start() }
    fun stop() { d.stop(); d.callback = null }
    override fun DrawScope.onDraw() {
        frame // read, so a new frame draws again
        d.setBounds(0, 0, size.width.roundToInt(), size.height.roundToInt())
        drawIntoCanvas { d.draw(it.nativeCanvas) }
    }
}

/** The animation in [bytes], playing while on screen and stopped when it leaves; null until decoded (or if it cannot be). */
@Composable
private fun rememberAnimation(bytes: ByteArray?, size: Int): Painter? {
    if (bytes == null) return null
    val drawable by produceState<AnimatedImageDrawable?>(null, bytes, size) {
        value = withContext(Dispatchers.IO) { runCatching { decodeAnimation(bytes, size) }.getOrNull() }
    }
    val d = drawable ?: return null
    val painter = remember(d) { AnimationPainter(d) }
    DisposableEffect(painter) {
        painter.start()
        onDispose { painter.stop() }
    }
    return painter
}

/**
 * Puts a picture into the message being gathered: a file on the PC is attached as it is; a picture that only
 * exists in a message (or on the watch) is saved on the PC first, so the agent receives the image itself.
 */
fun quoteImage(app: App, uri: String, shown: ImageBitmap, origin: String? = null) {
    val store = app.store
    val target = store.lastSessionId
    val here = app.ui.directory
    // The destination is decided at the long-press, not when the save finishes.
    AskState.gatherLater(store, target, here, "Quote the picture", save = {
        val path = when {
            uri.startsWith("file://") -> pcPath(uri, null, null) ?: ""
            uri.startsWith("/") -> uri
            uri.startsWith("gw:/watch/attachment?") -> {
                val q = uri.substringAfter('?').split('&').associate { it.substringBefore('=') to android.net.Uri.decode(it.substringAfter('=')) }.filterKeys { it != "size" }
                app.api.get("/watch/attachment", q + ("save" to "1"))["path"].text.also { if (it.isNotEmpty()) SavedCopies.put(it, origin) }
            }
            else -> {
                // A data: picture or a page view: send the pixels shown.
                val out = java.io.ByteArrayOutputStream()
                shown.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                io.ocwatch.app.net.LenientJson.parseToJsonElement(String(app.api.postBytes("/watch/mark", out.toByteArray())))["path"].text
            }
        }
        path.takeIf { it.isNotEmpty() }?.let { it to origin }
    }, done = { added -> if (added) "Picture quoted" else "Already quoted" })
}

/**
 * Long-press on a link: the whole of it joins the message being gathered. A web page travels as a quoted link
 * (the agent can open it); a file or document on the PC is attached itself, so the agent reads the file.
 */
fun quoteLink(app: App, raw: String, baseDir: String?) {
    val store = app.store
    val target = store.lastSessionId
    val t = raw.trim().trim('<', '>')
    fun file(path: String) {
        val draft = AskState.gather(target, app.ui.directory)
        store.toast(if (draft.draft.addFile(path)) "Quoted ${displayName(path)}" else "Already quoted")
    }
    when {
        t.startsWith("http://") || t.startsWith("https://") ->
            store.toast(if (AskState.gather(target, app.ui.directory).draft.addQuote(Quote(t, "Link"))) "Link quoted" else "Already quoted")
        t.startsWith("opencode://file") -> {
            val named = t.substringAfter('?', "").split('&').firstOrNull { it.startsWith("path=") }?.let { pctDecode(it.removePrefix("path=")) }
            val abs = named?.let { pcPath(it, baseDir, app.ui.directory, literal = true) }
            // Somewhere the watch cannot place: the words are quoted instead of attaching a guess.
            if (abs != null) file(abs) else store.toast(if (AskState.gather(target, app.ui.directory).draft.addQuote(Quote(named ?: t, "Path"))) "Quoted" else "Already quoted")
        }
        t.startsWith("opencode://") || t.startsWith("ssh://") || t.startsWith("mailto:") || t.startsWith("tel:") || t.startsWith("#") ->
            store.toast(if (AskState.gather(target, app.ui.directory).draft.addQuote(Quote(t, "Link"))) "Link quoted" else "Already quoted")
        else -> {
            val abs = pcPath(t, baseDir, app.ui.directory)
            // A path with nowhere to resolve it: quote the words rather than attach a guess.
            if (abs != null) file(abs) else store.toast(if (AskState.gather(target, app.ui.directory).draft.addQuote(Quote(t, "Path"))) "Quoted" else "Already quoted")
        }
    }
}

/**
 * A link's path as an absolute path on the PC: file URLs decoded, a ":line" or "#anchor" dropped, a relative path
 * taken from [base], and "~" from the home folder seen in [base] or [here]. Null when it cannot be known.
 */
fun pcPath(raw: String, base: String?, here: String?, literal: Boolean = false): String? {
    val lineSuffix = re(":\\d+(:\\d+)?$")
    // Spaces around a link in text are presentation; spaces inside a decoded or literal name are part of it.
    val p = when {
        // Already a decoded file name (an opencode://file path): every character is part of it.
        literal -> raw
        // A file URL: query, fragment and a ":line" come off while still encoded, then %XX is decoded, so a '%23'
        // or '%3A' in the name stays in the name and a '+' stays a '+'.
        raw.trim().startsWith("file://") -> pctDecode(raw.trim().removePrefix("file://").substringBefore('?').substringBefore('#').replace(lineSuffix, ""))
        // A plain path in text: a heading anchor or ":line" after it is not part of the name.
        else -> raw.trim().replace(re("#[^/#]*$"), "").replace(lineSuffix, "")
    }
    if (p.isEmpty()) return null
    val homeRe = re("^/(home/[^/]+|root)(?=/|$)")
    return when {
        p.startsWith("/") -> p
        p == "~" || p.startsWith("~/") -> listOfNotNull(base, here).firstNotNullOfOrNull { homeRe.find(it)?.value }?.let { it + p.drop(1) }
        !base.isNullOrEmpty() && base.startsWith("/") -> "$base/$p"
        else -> null
    }?.let { normPath(it) }
}

/** Long-press on a file in a message: the file itself is attached (bytes kept in the message are saved on the PC first). */
fun quoteAttachment(app: App, a: Attachment) {
    val store = app.store
    val target = store.lastSessionId
    val here = app.ui.directory
    // The destination is decided at the long-press, not when the save finishes.
    AskState.gatherLater(store, target, here, "Quote the file", save = {
        val path = a.ref?.let { ref ->
            val q = ref.split('&').associate { it.substringBefore('=') to android.net.Uri.decode(it.substringAfter('=')) }
            app.api.get("/watch/attachment", q + ("save" to "1"))["path"].text.ifEmpty { null }?.also { SavedCopies.put(it, a.path) }
        } ?: a.path
        path?.let { it to a.path }
    }, done = { added -> if (added) "Quoted ${a.name}" else "Already quoted" })
}

@Composable
fun RemoteImage(
    uri: String,
    modifier: Modifier = Modifier,
    size: Int = 420,
    scale: ContentScale = ContentScale.Fit,
    zoomUri: String? = null,
    origin: String? = null,
    /** False where the picture is part of another screen (a film's still, a voice note's wave): it is not opened by itself. */
    interactive: Boolean = true,
) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val pic by produceState<Picture?>(null, uri) { value = loadPicture(app, uri, size) }
    val p = pic
    val ctx = LocalContext.current
    // A GIF or animated WebP plays; until it is decoded (or if it cannot be) its first frame shows.
    val animation = rememberAnimation(p?.animation, size)
    // Tap to look closely; long-press to quote the picture (its first frame, for an animation) in the message being gathered.
    if (p != null) {
        val clicks = if (!interactive) modifier else modifier.combinedClickable(
            onClick = { nav.go("image", zoomUri ?: uri) },
            onLongClick = { Haptics.click(ctx); quoteImage(app, zoomUri ?: uri, p.still, origin) },
        )
        if (animation != null) Image(animation, null, clicks, contentScale = scale)
        else Image(p.still, null, clicks, contentScale = scale)
    }
    else Box(modifier.height(40.dp).background(T.c.surfaceHi), contentAlignment = Alignment.Center) { Icon(Ic.Image, null, Modifier.size(16.dp), tint = T.c.faint) }
}

// -------------------------------------------------------- pretty JSON text

fun prettyJson(e: JsonElement?, indent: String = ""): String = when (e) {
    null, is JsonNull -> "null"
    is JsonPrimitive -> if (e.isString) e.content else e.content
    is JsonArray -> if (e.isEmpty()) "[]" else e.joinToString("\n") { "$indent- " + prettyJson(it, "$indent  ").trimStart() }
    is JsonObject -> if (e.isEmpty()) "{}" else e.entries.joinToString("\n") { (k, v) ->
        if (v is JsonPrimitive || (v is JsonArray && v.isEmpty()) || (v is JsonObject && v.isEmpty())) "$indent$k: ${prettyJson(v)}"
        else "$indent$k:\n" + prettyJson(v, "$indent  ")
    }
}
