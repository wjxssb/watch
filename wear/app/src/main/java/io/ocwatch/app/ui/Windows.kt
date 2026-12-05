package io.ocwatch.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.SessionInfo
import io.ocwatch.app.data.Store
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.data.jobRunning
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

// A conversation is one place with windows in it (the user, 2026-12-04): the main conversation, the agents it sent
// out (research, reviewers, any subagent) and the commands it left running in the background (scripts, watchers,
// servers). They are switched inside the conversation, never listed beside it on the home page. A pill at the top
// says which window is shown and opens the switcher; a helper's line in the conversation opens its window directly;
// swiping back in a helper's window returns to the main one.

/** One window of a conversation. [key] is a session id (main, agents) or "job:<shell id>". */
sealed class Win(val key: String) {
    class Main(val id: String) : Win(id)
    class Agent(val id: String) : Win(id)
    class Job(val shellId: String, val sessionId: String, val command: String, val description: String, val started: Long) : Win(JOB + shellId)

    companion object { const val JOB = "job:" }
}

/** How a window stands, said by its ring and its mark. */
enum class WinState { Working, Waiting, Done, Failed, Stopped }

/**
 * A window asked for from another page (the conversation's menu): when the conversation [root] is back on screen it
 * shows window [key], or its switcher when [key] is null.
 */
object WindowRequest {
    var pending by mutableStateOf<Pair<String, String?>?>(null)
    fun ask(root: String, key: String?) { pending = root to key }
}

/** Opens a window of the conversation on screen (null outside a conversation). */
val LocalOpenWindow = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** The shell id of a command that was moved to the background ("Command moved to the background"), else null. */
fun backgroundShellId(p: Part): String? {
    if (p.name != "shell" && p.name != "bash") return null
    val m = p.metadata ?: return null
    val id = m["shellID"].text
    return id.takeIf { it.isNotEmpty() && p.done && m["status"].text == "running" }
}

/** The session a subagent call works in (once it started), else null. */
fun agentSessionId(p: Part): String? =
    if (p.name == "subagent" || p.name == "task") p.metadata?.get("sessionID").text?.takeIf { it.startsWith("ses") } else null

/** The windows of conversation [rootId]: the main one, its agents in the order sent out, then its background commands. */
internal fun windowsOf(store: Store, rootId: String): List<Win> {
    val out = ArrayList<Win>()
    out.add(Win.Main(rootId))
    val helpers = store.helpersOf(rootId)
    val seen = HashSet<String>()
    for (h in helpers) if (seen.add(h.id)) out.add(Win.Agent(h.id))
    // Agents the conversation names before their session was read: they are windows already.
    val held = listOfNotNull(store.heldTranscript(rootId)) + helpers.mapNotNull { store.heldTranscript(it.id) }
    for (t in held) for (m in t.items) for (p in m.parts) agentSessionId(p)?.let { if (seen.add(it)) out.add(Win.Agent(it)) }
    val jobs = LinkedHashMap<String, Win.Job>()
    for (t in held) for (m in t.items) for (p in m.parts) {
        val id = backgroundShellId(p) ?: continue
        val input = p.input.obj
        jobs[id] = Win.Job(id, t.sessionId, input["command"].text, input["description"].text, p.started.takeIf { it > 0 } ?: m.created)
    }
    // A command that reported back (ended, or went quiet) is a window even when the call that started it is in a part
    // of the conversation this watch has not read.
    for (t in held) for (m in t.items) {
        if (m.type != "synthetic" && m.type != "system") continue
        val key = returnedWindow(m) ?: continue
        if (!key.startsWith(Win.JOB)) continue
        val id = key.removePrefix(Win.JOB)
        if (id !in jobs) jobs[id] = Win.Job(id, t.sessionId, m.json["description"].text, "", m.created)
    }
    // A command the PC says is still running for a session that is not waiting on it is in the background too, even
    // when the call that started it is in a part of the conversation this watch has not read.
    for (info in store.jobsOf(rootId)) {
        val id = info["id"].text
        val sid = info.path("metadata", "sessionID").text
        if (id !in jobs && jobRunning(info) && !store.busy.containsKey(sid)) {
            jobs[id] = Win.Job(id, sid, info["command"].text, "", info.path("time", "started").long)
        }
    }
    out.addAll(jobs.values.sortedBy { it.started })
    return out
}

internal fun agentState(store: Store, id: String, info: SessionInfo?): WinState = when {
    store.pendingFor(id) > 0 -> WinState.Waiting
    store.busy.containsKey(id) -> WinState.Working
    // Its session not read yet: as its call says (still starting, or long finished), until the session is read.
    info == null -> agentCallOf(store, id).let { call ->
        when {
            call == null || !call.done -> WinState.Working
            call.status == "error" -> WinState.Failed
            call.metadata?.get("status").text == "running" -> WinState.Working   // sent to the background
            else -> WinState.Done
        }
    }
    info.outcome == "failed" -> WinState.Failed
    info.outcome == "interrupted" || info.outcome == "cancelled" -> WinState.Stopped
    else -> WinState.Done
}

internal fun jobState(info: JsonObject?): WinState = when (info?.get("status").text) {
    null, "", "running" -> WinState.Working
    // Ended by a signal (killed from outside, crashed) or with a code other than 0: failed. Exit 0: done.
    "exited" -> {
        val exit = (info?.get("exit") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        val signal = (info?.get("signal") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        if (signal.isNotEmpty() || (exit != null && exit != 0.0)) WinState.Failed else WinState.Done
    }
    "timeout" -> WinState.Failed
    "killed" -> WinState.Stopped
    else -> WinState.Done                      // "gone": ended and cleaned up
}

/** A window's look: its mark and colour, by what kind of helper it is. */
internal data class WinLook(val icon: ImageVector, val tint: Color, val kind: String)

@Composable
internal fun agentLook(agent: String): WinLook {
    val a = agent.lowercase()
    return when {
        a.contains("research") -> WinLook(Ic.Globe, T.c.blue, "Research")
        a.contains("review") -> WinLook(Ic.Eye, T.c.cyan, "Review")
        a.contains("explore") || a.contains("search") -> WinLook(Ic.Search, T.c.cyan, "Explore")
        a.contains("plan") -> WinLook(Ic.Target, T.c.yellow, "Plan")
        a.isEmpty() -> WinLook(Ic.Agent, T.c.purple, "Agent")
        else -> WinLook(Ic.Agent, T.c.purple, agent.replaceFirstChar { it.uppercase() })
    }
}

@Composable
internal fun jobLook(): WinLook = WinLook(Ic.Terminal, T.c.green, "Script")

/** What a window is called in a line: the agent's task, a command's description, else the command itself. */
internal fun winTitle(store: Store, w: Win): String = when (w) {
    is Win.Main -> store.session(w.id)?.title?.ifEmpty { "New session" } ?: "Conversation"
    is Win.Agent -> store.session(w.id)?.title?.ifEmpty { null } ?: agentCallOf(store, w.id)?.let { it.input.obj["description"].text } ?: "Agent"
    is Win.Job -> w.description.ifEmpty { w.command.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty() }.ifEmpty { "Command" }
}

/** The call that started agent [id], from the conversations this watch holds. */
internal fun agentCallOf(store: Store, id: String): Part? {
    val root = store.rootOf(id)
    val owner = store.session(id)?.ownerId?.ifEmpty { null } ?: root
    for (sid in listOf(owner, root).distinct()) {
        val t = store.heldTranscript(sid) ?: continue
        for (m in t.items.asReversed()) for (p in m.parts) if (agentSessionId(p) == id) return p
    }
    return null
}

/** The agent kind of window [id] ("research", "reviewer"…): its session's agent, else the call's. */
internal fun agentKind(store: Store, id: String): String =
    store.session(id)?.agent?.ifEmpty { null } ?: agentCallOf(store, id)?.input.obj["agent"].text

@Composable
internal fun winLook(store: Store, w: Win): WinLook = when (w) {
    is Win.Main -> WinLook(Ic.Chat, T.c.accent, "Main")  // the conversation itself
    is Win.Agent -> agentLook(agentKind(store, w.id))
    is Win.Job -> jobLook()
}

@Composable
internal fun winState(store: Store, w: Win): WinState = when (w) {
    is Win.Main -> if (store.pendingFor(w.id) > 0) WinState.Waiting else if (store.busy.containsKey(w.id)) WinState.Working else WinState.Done
    is Win.Agent -> agentState(store, w.id, store.session(w.id))
    is Win.Job -> jobState(store.shells[w.shellId])
}

/** When a window's work began and (if over) ended, for "2m" / "took 4m". */
internal fun winSpan(store: Store, w: Win): Pair<Long, Long> = when (w) {
    is Win.Main -> 0L to 0L
    is Win.Agent -> {
        val info = store.session(w.id)
        val call = agentCallOf(store, w.id)
        val start = info?.created?.takeIf { it > 0 } ?: call?.started ?: 0L
        val end = if (store.busy.containsKey(w.id)) 0L else info?.updated ?: 0L
        start to end
    }
    is Win.Job -> {
        val info = store.shells[w.shellId]
        (info?.path("time", "started")?.long?.takeIf { it > 0 } ?: w.started) to (info?.path("time", "completed")?.long ?: 0L)
    }
}

/**
 * A window's mark: its icon on a disc of its colour, ringed by how it stands — a turning arc while it works, an
 * amber ring while it waits for the wearer; a small badge says done (green), failed (red) or stopped.
 */
@Composable
internal fun WinAvatar(look: WinLook, state: WinState, size: Dp = 30.dp, selected: Boolean = false, badge: Boolean = true) {
    val ring by animateColorAsState(
        when (state) { WinState.Working -> look.tint; WinState.Waiting -> T.c.yellow; WinState.Failed -> T.c.red; else -> Color.Transparent },
        tween(300), label = "ring",
    )
    val turn = if (state == WinState.Working) {
        val t = rememberInfiniteTransition(label = "win")
        t.animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "turn").value
    } else 0f
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(size - 5.dp).clip(CircleShape).background(look.tint.copy(alpha = if (selected) 0.32f else 0.18f)),
            contentAlignment = Alignment.Center,
        ) { Icon(look.icon, null, Modifier.size(size * 0.46f), tint = look.tint) }
        Canvas(Modifier.size(size)) {
            val w = 1.8.dp.toPx()
            val box = Size(this.size.width - w, this.size.height - w)
            val at = Offset(w / 2, w / 2)
            if (state == WinState.Working) {
                drawArc(ring.copy(alpha = 0.16f), 0f, 360f, false, at, box, style = Stroke(w))
                drawArc(ring, turn - 90f, 110f, false, at, box, style = Stroke(w, cap = StrokeCap.Round))
            } else if (ring.alpha > 0f) drawArc(ring, 0f, 360f, false, at, box, style = Stroke(w))
        }
        val mark = if (!badge) null else when (state) {
            WinState.Done -> T.c.green to Ic.Check
            WinState.Failed -> T.c.red to Ic.Close
            WinState.Stopped -> T.c.muted to Ic.Stop
            WinState.Waiting -> T.c.yellow to Ic.Shield
            else -> null
        }
        androidx.compose.animation.AnimatedVisibility(
            mark != null && size >= 22.dp, Modifier.align(Alignment.BottomEnd),
            enter = scaleIn(spring(dampingRatio = 0.5f, stiffness = 500f)), exit = scaleOut(tween(120)),
        ) {
            val (c, ic) = mark ?: (T.c.green to Ic.Check)
            Box(Modifier.size(size * 0.38f).clip(CircleShape).background(T.c.bg).padding(1.dp).clip(CircleShape).background(c), contentAlignment = Alignment.Center) {
                Icon(ic, null, Modifier.size(size * 0.24f), tint = Color(0xFF101012))
            }
        }
    }
}

/** "2m", "1h 4m": how long a window has worked, or worked for. */
internal fun spanShort(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m"
        else -> "${s / 3600}h ${(s % 3600) / 60}m"
    }
}

internal fun stateWord(state: WinState): String = when (state) {
    WinState.Working -> "Working"
    WinState.Waiting -> "Waiting for you"
    WinState.Done -> "Done"
    WinState.Failed -> "Failed"
    WinState.Stopped -> "Stopped"
}

/** A state's colour; working is the window's own colour (a research agent works in blue, a script in green). */
@Composable
internal fun stateColor(state: WinState, working: Color = T.c.accent): Color = when (state) {
    WinState.Working -> working
    WinState.Waiting -> T.c.yellow
    WinState.Done -> T.c.green
    WinState.Failed -> T.c.red
    WinState.Stopped -> T.c.muted
}

/** The state of a window and its time, as a short line: "Working · 2m", "Done · 4m". */
@Composable
internal fun stateLine(store: Store, w: Win, state: WinState): String {
    val (start, end) = winSpan(store, w)
    val now by produceState(System.currentTimeMillis(), state) { while (state == WinState.Working || state == WinState.Waiting) { value = System.currentTimeMillis(); delay(1000) } }
    val took = when {
        start <= 0 -> 0L
        state == WinState.Working || state == WinState.Waiting -> now - start
        end > start -> end - start
        else -> 0L
    }
    // A script runs; an agent works.
    val word = if (w is Win.Job && state == WinState.Working) "Running" else stateWord(state)
    return word + if (took in 1000..(48 * 3600_000L)) " · " + spanShort(took) else ""
}

// ------------------------------------------------------------------ the pill

/**
 * At the top of a conversation that has windows: which one is shown and how many there are. In the main window it
 * stacks the helpers' marks (the ones at work turning); in a helper's window it shows that helper. Tap: the switcher.
 */
@Composable
fun BoxScope.WindowPill(store: Store, wins: List<Win>, shown: Win, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val press = rememberPress(0.92f)
    val helpers = wins.drop(1)
    val working = helpers.count { winState(store, it).let { s -> s == WinState.Working || s == WinState.Waiting } }
    val said = if (shown is Win.Main) "${helpers.size} windows, $working working. Switch window" else "${winLook(store, shown).kind}: ${winTitle(store, shown)}. Switch window"
    Row(
        Modifier.align(Alignment.TopCenter).padding(top = 12.dp).height(24.dp).widthIn(max = 104.dp)
            .pressScale(press).shadow(5.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(CircleShape).background(Color(0xF01A1A1F)).border(1.dp, T.c.line, CircleShape)
            .semantics { contentDescription = said }
            .pressClick(press) { Haptics.tick(ctx); onClick() }
            .padding(start = 3.dp, end = 8.dp)
            .animateContentSize(spring(dampingRatio = 0.8f, stiffness = 600f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.animation.AnimatedContent(shown.key, label = "pill", transitionSpec = {
            (fadeIn(tween(180)) + scaleIn(tween(200), initialScale = 0.8f)).togetherWith(fadeOut(tween(120)))
        }) { key ->
            val w = wins.firstOrNull { it.key == key } ?: shown
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (w is Win.Main) {
                    // The helpers' marks side by side, overlapping a little: at a glance, how many and which are at work.
                    // The ones at work (or waiting for the wearer) first, then the newest: not the oldest finished ones.
                    val states = helpers.map { winState(store, it) }
                    val shownHelpers = helpers.indices.sortedWith(compareBy<Int>({
                        when (states[it]) { WinState.Waiting -> 0; WinState.Working -> 1; else -> 2 }
                    }, { -it })).take(3).map { helpers[it] }
                    Row(horizontalArrangement = Arrangement.spacedBy((-3).dp)) {
                        for (h in shownHelpers) WinAvatar(winLook(store, h), winState(store, h), size = 18.dp)
                    }
                    if (helpers.size > 3) {
                        Spacer(Modifier.width(3.dp))
                        Text("+${helpers.size - 3}", style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.muted, maxLines = 1)
                    }
                } else {
                    WinAvatar(winLook(store, w), winState(store, w), size = 18.dp)
                    Spacer(Modifier.width(4.dp))
                    Text(winLook(store, w).kind, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = winLook(store, w).tint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 62.dp))
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        Icon(Ic.Down, null, Modifier.size(11.dp), tint = T.c.faint)
    }
}

// -------------------------------------------------------------- the switcher

/**
 * Every window of the conversation, on a sheet over it: the main conversation first, then its agents, then the
 * commands left running in the background. The window on screen is marked; a tap shows another one in its place.
 */
@Composable
fun WindowSwitcher(store: Store, wins: List<Win>, shown: Win, onPick: (Win) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val state = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val agents = wins.filterIsInstance<Win.Agent>()
    val jobs = wins.filterIsInstance<Win.Job>()
    val main = wins.first()
    // Opened on the window that is shown, so the wearer sees where they are first.
    LaunchedEffect(Unit) {
        val i = wins.indexOfFirst { it.key == shown.key }
        val index = when {
            i <= 0 -> 0
            shown is Win.Agent -> 2 + agents.indexOfFirst { it.key == shown.key }
            else -> 2 + agents.size + (if (agents.isEmpty()) 0 else 1) + jobs.indexOfFirst { it.key == shown.key }
        }
        if (index > 1) runCatching { state.scrollToItem(index) }
    }
    // Swiping it away closes the sheet, never the conversation under it.
    val swipe = androidx.wear.compose.foundation.rememberSwipeToDismissBoxState()
    androidx.wear.compose.foundation.BasicSwipeToDismissBox(onDismissed = onClose, state = swipe) { isBackground ->
    if (isBackground) Box(Modifier.fillMaxSize().background(T.c.bg)) else
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        ScreenScaffold(scrollState = state, contentPadding = PaddingValues(start = 13.dp, end = 13.dp, top = 28.dp, bottom = 30.dp), timeText = {}) { padding ->
            TransformingLazyColumn(
                state = state, contentPadding = padding, modifier = Modifier.fillMaxSize().turnToScroll(state),
                verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "head") {
                    Row(morph(spec).padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Ic.Stack, null, Modifier.size(13.dp), tint = T.c.muted)
                        Spacer(Modifier.width(5.dp))
                        Text("${wins.size}", style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.muted)
                    }
                }
                item(key = main.key) { WinRow(store, main, main.key == shown.key, morph(spec)) { onPick(main) } }
                if (agents.isNotEmpty()) item(key = "agents") { SheetSection(Ic.Agent, "Agents", agents.size, morph(spec)) }
                items(agents.size, key = { agents[it].key }) { i -> WinRow(store, agents[i], agents[i].key == shown.key, morph(spec)) { onPick(agents[i]) } }
                if (jobs.isNotEmpty()) item(key = "jobs") { SheetSection(Ic.Terminal, "Background", jobs.size, morph(spec)) }
                items(jobs.size, key = { jobs[it].key }) { i -> WinRow(store, jobs[i], jobs[i].key == shown.key, morph(spec)) { onPick(jobs[i]) } }
            }
        }
        TopFade()
        BottomFade()
    }
    }
}

@Composable
private fun SheetSection(icon: ImageVector, text: String, n: Int, modifier: Modifier) {
    Row(modifier.fillMaxWidth().padding(start = 14.dp, top = 5.dp, bottom = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(11.dp), tint = T.c.faint)
        Spacer(Modifier.width(5.dp))
        Text(text, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.faint, maxLines = 1)
        Spacer(Modifier.width(4.dp))
        Text("$n", style = T.t.tiny, color = T.c.faint, maxLines = 1)
    }
}

/** One window in the switcher: its mark, what it is doing, how it stands. */
@Composable
private fun WinRow(store: Store, w: Win, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val look = winLook(store, w)
    val state = winState(store, w)
    val title = winTitle(store, w)
    val press = rememberPress()
    val shape = RoundedCornerShape(22.dp)
    val line = when (w) {
        is Win.Main -> if (state == WinState.Done) "" else stateWord(state)
        else -> stateLine(store, w, state)
    }
    Row(
        modifier.fillMaxWidth().heightIn(min = 50.dp).pressScale(press).clip(shape)
            .background(if (selected) look.tint.copy(alpha = 0.16f) else T.c.surface)
            .then(if (selected) Modifier.border(1.dp, look.tint.copy(alpha = 0.55f), shape) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = "${look.kind}, $title, $line" + if (selected) ", shown" else "" }
            .pressClick(press) { Haptics.tick(ctx); onClick() }
            .padding(start = 7.dp, end = 11.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WinAvatar(look, state, size = 34.dp, selected = selected, badge = w !is Win.Main)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(look.kind, style = T.t.tiny, color = look.tint, maxLines = 1)
                if (line.isNotEmpty()) {
                    Text(" · ", style = T.t.tiny, color = T.c.faint, maxLines = 1)
                    Text(line, style = T.t.tiny, color = stateColor(state, look.tint).copy(alpha = if (state == WinState.Done) 0.85f else 1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ------------------------------------------------- helpers inside the conversation

/**
 * A helper as it appears in the conversation that sent it out: one line with its mark (turning while it works), its
 * task and how it stands. A tap opens its window in place. Used for subagent calls and background commands alike.
 */
@Composable
internal fun HelperLine(store: Store, w: Win, grouped: Boolean, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val look = winLook(store, w)
    val state = winState(store, w)
    val press = rememberPress(if (grouped) 0.98f else 0.965f)
    Row(
        Modifier.fillMaxWidth().pressScale(press)
            .then(if (grouped) Modifier else Modifier.clip(RoundedCornerShape(14.dp)).background(T.c.surface))
            .semantics(mergeDescendants = true) { contentDescription = "${look.kind}, ${winTitle(store, w)}, ${stateWord(state)}. Open its window" }
            .pressClick(press) { Haptics.tick(ctx); onOpen() }
            .padding(start = 6.dp, end = 9.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WinAvatar(look, state, size = 24.dp)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(winTitle(store, w), style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // At work the turning ring says so: the line is its kind and time. Otherwise the line says how it ended.
            val line = stateLine(store, w, state).let { if (state == WinState.Working) it.substringAfter(" · ", "") else it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(look.kind, style = T.t.tiny, color = look.tint.copy(alpha = 0.9f), maxLines = 1)
                if (line.isNotEmpty()) Text(" · $line", style = T.t.tiny, color = if (state == WinState.Done || state == WinState.Working) T.c.muted else stateColor(state), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(4.dp))
        Icon(Ic.Forward, null, Modifier.size(12.dp), tint = T.c.faint)
    }
}

/**
 * The top of a helper's window: its mark large, what kind of helper, its task, how it stands and for how long, and
 * which conversation sent it out (tap: back to it).
 */
@Composable
internal fun HelperHead(store: Store, w: Win, rootTitle: String, onMain: () -> Unit) {
    val look = winLook(store, w)
    val state = winState(store, w)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        WinAvatar(look, state, size = 44.dp)
        Spacer(Modifier.height(4.dp))
        Text(look.kind.uppercase(), style = T.t.tiny.copy(fontWeight = FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.TextUnit(1.2f, androidx.compose.ui.unit.TextUnitType.Sp)), color = look.tint, maxLines = 1)
        Spacer(Modifier.height(1.dp))
        Text(winTitle(store, w), style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp))
        Spacer(Modifier.height(4.dp))
        val c = stateColor(state, look.tint)
        Row(
            Modifier.clip(CircleShape).background(c.copy(alpha = 0.13f)).padding(horizontal = 9.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state == WinState.Working) { Spinner(c, size = 9.dp); Spacer(Modifier.width(4.dp)) }
            Text(stateLine(store, w, state), style = T.t.tiny.copy(fontWeight = FontWeight.Medium), color = c, maxLines = 1)
        }
        Spacer(Modifier.height(5.dp))
        val press = rememberPress(0.95f)
        val ctx = LocalContext.current
        Row(
            Modifier.pressScale(press).clip(CircleShape).pressClick(press) { Haptics.tick(ctx); onMain() }.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Ic.Back, null, Modifier.size(11.dp), tint = T.c.faint)
            Spacer(Modifier.width(4.dp))
            Text(rootTitle, style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 130.dp))
        }
    }
}

/** What a helper was asked to do: its first message, as a folded card (tap to read it whole). */
@Composable
internal fun TaskCard(text: String, tint: Color, onOpen: () -> Unit) {
    val press = rememberPress()
    Column(
        Modifier.fillMaxWidth().pressScale(press).clip(RoundedCornerShape(14.dp)).background(T.c.surface)
            .border(1.dp, tint.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
            .pressClick(press, onClick = onOpen).padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Target, null, Modifier.size(11.dp), tint = tint)
            Spacer(Modifier.width(4.dp))
            Text("Task", style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = tint, maxLines = 1)
        }
        Spacer(Modifier.height(3.dp))
        Text(text.trim(), style = T.t.small, color = T.c.muted, maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
}

/** Behind a helper's window while it is swiped away: the conversation it returns to. */
@Composable
internal fun MainBackdrop(store: Store, rootId: String) {
    Box(Modifier.fillMaxSize().background(T.c.bg), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 30.dp)) {
            WinAvatar(WinLook(Ic.Chat, T.c.accent, "Main"), if (store.busy.containsKey(rootId)) WinState.Working else WinState.Done, size = 36.dp, badge = false)
            Spacer(Modifier.height(6.dp))
            Text(store.session(rootId)?.title?.ifEmpty { "New session" } ?: "", style = T.t.body, color = T.c.muted, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------------------------------------------------- a background command

/**
 * A command left running in the background, as a window: what it is, how it stands, and the end of its output,
 * following while it runs. Stop while it runs; the main window otherwise.
 */
@Composable
internal fun JobWindow(store: Store, w: Win.Job, rootTitle: String, rootDir: String?, onMain: () -> Unit) {
    val info = store.shells[w.shellId]
    // Its own folder (a helper's command can be in another one than the conversation's).
    // Its place is where it was started (kept with its record), else its session's folder.
    val placed = info?.get("_loc").text.isNotEmpty() || store.session(w.sessionId) != null || w.sessionId.isEmpty()
    val dir = info?.get("_loc").text.ifEmpty { null } ?: store.session(w.sessionId)?.directory?.ifEmpty { null } ?: store.jobDir(info, rootDir)
    // Read where it lives: once its session (and so its folder) is known, never from a guessed folder.
    LaunchedEffect(w.shellId, placed) { if (placed) store.learnJob(w.shellId, dir) else store.learn(w.sessionId) }
    val state = jobState(info)
    var output by remember(w.shellId) { mutableStateOf("") }
    var failed by remember(w.shellId) { mutableStateOf(false) }
    // Output is read where the command lives: not before its session's folder is known, and again if it changes.
    LaunchedEffect(w.shellId, state == WinState.Working, dir, placed) {
        if (!placed) return@LaunchedEffect
        // The output is paged by byte cursor from the start: read from near its end, then follow what is added
        // (jumping to the end again when it outruns the reading).
        var cursor = -1L
        var text = ""
        while (true) {
            val ok = runCatching {
                suspend fun page(from: Long, limit: Long) = store.api.data("/api/shell/${w.shellId}/output", store.api.loc(dir) + mapOf("cursor" to from.toString(), "limit" to limit.toString())).obj
                if (cursor < 0) {
                    val size = page(0, 1)["size"].long
                    cursor = (size - TAIL_BYTES).coerceAtLeast(0)
                    text = ""
                }
                val r = page(cursor, TAIL_BYTES)
                text = (text + r["output"].text).takeLast(TAIL_BYTES.toInt())
                cursor = r["cursor"].long
                val size = r["size"].long
                if (size - cursor > TAIL_BYTES) cursor = -1
                output = text
                failed = false
                cursor in 0..size && cursor >= size
            }
            if (ok.isFailure) failed = output.isEmpty()
            // Ended and read to its end: nothing more will come.
            if (state != WinState.Working && ok.getOrNull() == true) break
            if (state != WinState.Working && ok.isFailure) break
            delay(1500)
        }
    }
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val chunks = remember(output) { output.takeLast(12000).trimEnd().let { if (it.isBlank()) emptyList() else splitForList(it, 600).filter { c -> c.isNotBlank() } } }
    var follow by remember(w.shellId) { mutableStateOf(true) }
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress to listState.lastScrolledBackward }.collect { (moving, back) ->
            if (moving && back) follow = false
            if (!moving && listState.layoutInfo.visibleItems.any { it.key == "end" }) follow = true
        }
    }
    LaunchedEffect(chunks.size, output.length) { if (follow && chunks.isNotEmpty()) runCatching { listState.scrollToItem(chunks.size + 2) } }
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        ScreenScaffold(scrollState = listState, contentPadding = PaddingValues(start = 13.dp, end = 13.dp, top = 42.dp, bottom = 46.dp), timeText = {}, scrollIndicator = null) { padding ->
            TransformingLazyColumn(
                state = listState, contentPadding = padding, modifier = Modifier.fillMaxSize().turnToScroll(listState),
                verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "head") { Box(morph(spec)) { HelperHead(store, w, rootTitle, onMain) } }
                item(key = "cmd") {
                    Text(
                        "$ " + w.command.ifEmpty { info["command"].text }, style = T.t.monoSmall, color = T.c.text, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        modifier = morph(spec).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(T.c.surface).padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
                items(chunks.size, key = { "o$it" }) { i ->
                    Text(
                        chunks[i], style = T.t.monoSmall, color = T.c.muted,
                        modifier = morph(spec).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B0B0D)).padding(horizontal = 7.dp, vertical = 5.dp),
                    )
                }
                item(key = "end") {
                    Box(morph(spec).fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                        when {
                            state == WinState.Working -> Dots(color = T.c.green)
                            chunks.isEmpty() && failed -> Text("The output is gone", style = T.t.tiny, color = T.c.faint)
                            chunks.isEmpty() -> Text("No output", style = T.t.tiny, color = T.c.faint)
                            else -> {
                                val exit = info?.get("exit")
                                Text(stateWord(state) + if (exit != null && info["status"].text == "exited") " · exit ${(exit as? kotlinx.serialization.json.JsonPrimitive)?.content}" else "", style = T.t.tiny, color = stateColor(state))
                            }
                        }
                    }
                }
            }
        }
        TopFade()
        BottomFade()
        // Stopping kills it and cannot be undone: the first tap asks ("Stop?", for 3 s), the second stops.
        var armed by remember(w.shellId) { mutableStateOf(false) }
        LaunchedEffect(armed) { if (armed) { delay(3000); armed = false } }
        val ctx = LocalContext.current
        // At the end of the output only (like Reply in a conversation): never over the head or what is being read.
        val atEnd by remember(listState) { androidx.compose.runtime.derivedStateOf { listState.layoutInfo.visibleItems.any { it.key == "end" } } }
        FloatingAction(
            if (state == WinState.Working) (if (armed) "Stop?" else "Stop") else "Main", if (state == WinState.Working) Ic.Stop else Ic.Back,
            visible = atEnd || armed,
            container = if (state == WinState.Working) (if (armed) T.c.red else T.c.red.copy(alpha = 0.55f)) else T.c.surfaceHi,
            content = if (state == WinState.Working) Color(0xFF2A0B0E) else T.c.text,
        ) {
            if (state == WinState.Working && !armed) { armed = true; Haptics.tick(ctx) }
            else if (state == WinState.Working) store.act("Stop") {
                armed = false
                // OpenCode's `shell.stop` (POST /api/shell/:id/stop, protocol groups/shell.ts; the gateway forwards every
                // /api/ path): kills it, keeps its record and output. What the PC answers is how it stands (a command
                // that ended on its own meanwhile keeps its exit).
                val r = store.api.post("/api/shell/${w.shellId}/stop", null, store.api.loc(dir))
                val record = (r["data"] ?: r).obj?.takeIf { it["id"].text == w.shellId }
                if (record != null) store.replaceShell(record, dir)
                else store.learnAgain(w.shellId, dir)
            } else onMain()
        }
    }
}

/** How much of a background command's output its window keeps (its end). */
private const val TAIL_BYTES = 16_000L

/** A call that is a window of the conversation: a subagent (once it has a session, or while it starts) or a background command. */
fun isHelperPart(p: Part): Boolean =
    // A failed call stays a tool line, with its own error and details (the agent's window is in the switcher).
    ((p.name == "subagent" || p.name == "task") && p.status != "error" && p.error.isEmpty() && (agentSessionId(p) != null || !p.done)) ||
        backgroundShellId(p) != null

/** Who is asking, for a request: the conversation's title, or "Research · <its task>" when one of its agents asks. */
@Composable
internal fun requesterLine(store: Store, sessionId: String): String? {
    val s = store.session(sessionId) ?: return null
    return if (s.ownerId.isNotEmpty()) agentLook(s.agent).kind + " · " + s.title else s.title.ifEmpty { null }
}
