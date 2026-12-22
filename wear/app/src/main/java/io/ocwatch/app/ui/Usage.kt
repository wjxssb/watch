package io.ocwatch.app.ui

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.data.Store
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.async
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Usage (the user, 2026-12-04): the 28 days are days one can open, one at a time; and what the work cost can be
// worked out with prices the wearer sets per model, next to what OpenCode itself recorded, to check one by the other.

// ------------------------------------------------------------------- prices

/** A model's prices, in dollars per million tokens. Thinking is billed as output (as the providers do). */
data class Price(val input: Double = 0.0, val output: Double = 0.0, val cacheRead: Double = 0.0, val cacheWrite: Double = 0.0) {
    val set: Boolean get() = input > 0 || output > 0 || cacheRead > 0 || cacheWrite > 0

    /** What [tokens] (OpenCode's {input, output, reasoning, cache:{read, write}}) cost at these prices. */
    fun cost(tokens: JsonObject?): Double {
        if (tokens == null) return 0.0
        val out = tokens["output"].long + tokens["reasoning"].long
        return (tokens["input"].long * input + out * output +
            tokens.path("cache", "read").long * cacheRead + tokens.path("cache", "write").long * cacheWrite) / 1_000_000.0
    }

    /** "In 3 · Out 15" — only what is set, per million tokens. */
    fun short(): String = listOfNotNull(
        input.takeIf { it > 0 }?.let { "In ${money(it)}" }, output.takeIf { it > 0 }?.let { "Out ${money(it)}" },
        cacheRead.takeIf { it > 0 }?.let { "Cache ${money(it)}" }, cacheWrite.takeIf { it > 0 }?.let { "Write ${money(it)}" },
    ).joinToString(" · ")
}

/** Prices set on this watch, per model ("provider/model"). */
object Prices {
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("ocw-prices", Context.MODE_PRIVATE)
    /** Changes whenever a price is set, so what shows a cost reads it again. */
    var version by mutableIntStateOf(0)
        private set

    fun get(ctx: Context, key: String): Price {
        version
        val raw = sp(ctx).getString(key, null) ?: return Price()
        val v = raw.split(',').map { it.toDoubleOrNull() ?: 0.0 }
        return Price(v.getOrElse(0) { 0.0 }, v.getOrElse(1) { 0.0 }, v.getOrElse(2) { 0.0 }, v.getOrElse(3) { 0.0 })
    }

    fun put(ctx: Context, key: String, p: Price) {
        val e = sp(ctx).edit()
        if (p.set) e.putString(key, listOf(p.input, p.output, p.cacheRead, p.cacheWrite).joinToString(",")) else e.remove(key)
        e.apply()
        version++
    }
}

/** The key a model's price is kept under. */
internal fun priceKey(m: JsonObject): String = m.path("model", "providerID").text + "/" + m.path("model", "id").text

/** A model as a short name: "glm-5.3 · max". */
internal fun modelName(m: JsonObject): String =
    m.path("model", "id").text.ifEmpty { "Not recorded" } + m.path("model", "variant").text.let { v -> if (v.isEmpty() || v == "default") "" else " · $v" }

/** Dollars, short: $0.42, $12.3, $1.2k. */
internal fun money(v: Double): String = when {
    v == 0.0 -> "$0"
    v < 0.01 -> "<$0.01"
    v < 100 -> String.format(Locale.US, "$%.2f", v)
    v < 10_000 -> String.format(Locale.US, "$%.0f", v)
    else -> String.format(Locale.US, "$%.1fk", v / 1000)
}

// -------------------------------------------------------------------- query

/**
 * OpenCode's usage numbers between two times, by this watch's calendar (days were UTC days before: after 4 pm "today"
 * was tomorrow). For a day at most: over months it holds the whole server up (see UsageBook).
 */
internal suspend fun usage(store: Store, from: Long, to: Long): JsonObject =
    store.api.data(
        "/api/experimental/session/stats",
        mapOf("timezone" to ZoneId.systemDefault().id, "from" to from.toString(), "to" to to.toString()),
    ).obj ?: JsonObject(emptyMap())

private val DAY_LABEL = DateTimeFormatter.ofPattern("EEE M/d", Locale.US)
private val DAY_TITLE = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US)

// ----------------------------------------------------------- token kinds

/** One kind of token: its mark, colour, short name, and where it sits in OpenCode's tokens and in a price. */
internal data class Kind(val id: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val name: String, val of: (JsonObject?) -> Long, val price: (Price) -> Double)

@Composable
internal fun kindColor(id: String): Color = when (id) {
    "in" -> T.c.purple
    "out" -> T.c.accent
    "think" -> T.c.yellow
    "read" -> T.c.blue
    else -> T.c.cyan
}

/** The five kinds, in the order they read: what went in, what came out, thinking, then the cache. */
internal val KINDS = listOf(
    Kind("in", Ic.ArrowDown, "Input", { it["input"].long }, { it.input }),
    Kind("out", Ic.ArrowUp, "Output", { it["output"].long }, { it.output }),
    Kind("think", Ic.Thought, "Thinking", { it["reasoning"].long }, { it.output }),   // billed as output
    Kind("read", Ic.Stack, "Cache read", { it.path("cache", "read").long }, { it.cacheRead }),
    Kind("write", Ic.Pencil, "Cache write", { it.path("cache", "write").long }, { it.cacheWrite }),
)

internal fun tokenTotal(t: JsonObject?): Long = KINDS.sumOf { it.of(t) }

/** What one kind cost at the wearer's prices, over [models] (each with its own price); null when none is set. */
internal fun kindCost(ctx: Context, models: List<JsonObject>, kind: Kind): Double? {
    var any = false
    var sum = 0.0
    for (m in models) {
        val p = Prices.get(ctx, priceKey(m))
        if (!p.set) continue
        any = true
        sum += kind.of(m["tokens"].obj) * kind.price(p) / 1_000_000.0
    }
    return if (any) sum else null
}

/**
 * Tokens by kind: one bar split by share, then a line per kind (mark, name, amount, and its cost at your prices
 * when set). The bar and the marks share colours, so the bar reads without the words.
 */
@Composable
internal fun TokenKinds(tokens: JsonObject?, models: List<JsonObject>, modifier: Modifier) {
    val ctx = LocalContext.current
    Prices.version
    val total = tokenTotal(tokens).coerceAtLeast(1L).toFloat()
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(T.c.surface).padding(horizontal = 11.dp, vertical = 9.dp)) {
        Row(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(T.c.line)) {
            for (k in KINDS) {
                val v = k.of(tokens)
                if (v > 0) Box(Modifier.weight((v / total).coerceAtLeast(0.006f)).fillMaxHeight().background(kindColor(k.id)))
            }
        }
        Spacer(Modifier.height(6.dp))
        for (k in KINDS) {
            val v = k.of(tokens)
            val c = kindColor(k.id)
            val cost = kindCost(ctx, models, k)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 26.dp).semantics(mergeDescendants = true) {
                    contentDescription = "${k.name} ${compactNumber(v)} tokens" + (cost?.let { ", ${money(it)}" } ?: "")
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(20.dp).clip(CircleShape).background(c.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    Icon(k.icon, null, Modifier.size(11.dp), tint = c)
                }
                Spacer(Modifier.width(7.dp))
                Text(k.name, style = T.t.tiny, color = T.c.muted, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                // The amount, and under it (once a price is set) what it costs: the name keeps the whole width.
                Column(horizontalAlignment = Alignment.End) {
                    Text(compactNumber(v), style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = if (v > 0) T.c.text else T.c.faint, maxLines = 1)
                    if (cost != null && cost > 0) Text(money(cost), style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.accent, maxLines = 1)
                }
            }
        }
    }
}

/** The big figure at the top: all the tokens, and small marks (sessions, messages, subagents: those there are). */
@Composable
private fun UsageHead(label: String, tokens: JsonObject?, s: JsonObject, modifier: Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (label.isNotEmpty()) Text(label, style = T.t.tiny, color = T.c.muted, maxLines = 1)
        Text(compactNumber(tokenTotal(tokens)), style = T.t.display, color = T.c.accent, maxLines = 1)
        Text("tokens", style = T.t.tiny, color = T.c.faint, maxLines = 1)
        Spacer(Modifier.height(5.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((icon, value) in listOf(Ic.Chat to s["sessions"].long, Ic.Send to s["prompts"].long, Ic.Agent to s["subagents"].long).filter { it.second > 0 }) {
                Row(Modifier.clip(CircleShape).background(T.c.surface).padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, Modifier.size(11.dp), tint = T.c.muted)
                    Spacer(Modifier.width(3.dp))
                    Text(compactNumber(value), style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ agents

/** Usage per agent, from the gateway (null when it cannot say: an older gateway, or the PC not answering). */
internal suspend fun agentUsage(store: Store, from: Long? = null, to: Long? = null): List<JsonObject>? = runCatching {
    store.api.get("/watch/usage/agents", mapOf("from" to from?.toString(), "to" to to?.toString()))["agents"].arr.mapNotNull { it.obj }
}.getOrNull()

/** An agent's models in the shape the stats give them ({model:{…}, tokens, cost}), so prices and rows apply alike. */
internal fun agentModels(a: JsonObject): List<JsonObject> = a["models"].arr.mapNotNull { it.obj }.map { m ->
    io.ocwatch.app.net.jsonOf(
        "model" to mapOf("providerID" to m["providerID"].text, "id" to m["id"].text, "variant" to m["variant"].text),
        "tokens" to m["tokens"], "cost" to m["cost"], "sessions" to m["sessions"],
    )
}

@Composable
internal fun usageAgentLook(agent: String): WinLook = when (agent) {
    "build" -> WinLook(Ic.Wrench, T.c.accent, "Build")
    "script" -> WinLook(Ic.Terminal, T.c.green, "Scripts")
    "other" -> WinLook(Ic.More, T.c.muted, "Other")
    "create" -> WinLook(Ic.Plus, T.c.purple, "Create")
    "debugger" -> WinLook(Ic.Wrench, T.c.red, "Debugger")
    else -> agentLook(agent).let { if (it.kind == "Agent") it else it.copy(kind = agent.replaceFirstChar { c -> c.uppercase() }) }
}

/** Agents, the most tokens first: each a line with its mark, name, share of the whole and amount. The rest fold. */
@Composable
private fun AgentRow(a: JsonObject, share: Float, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val look = usageAgentLook(a["agent"].text)
    val tokens = tokenTotal(a["tokens"].obj)
    val press = rememberPress()
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(press).clip(RoundedCornerShape(24.dp)).background(T.c.surface)
            .semantics(mergeDescendants = true) { contentDescription = "${look.kind}, ${compactNumber(tokens)} tokens, ${a["sessions"].long} sessions" }
            .pressClick(press) { Haptics.tick(ctx); onClick() }.padding(start = 8.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(look.tint.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(look.icon, null, Modifier.size(15.dp), tint = look.tint)
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(look.kind, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(compactNumber(tokens), style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = look.tint, maxLines = 1)
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(T.c.line)) {
                    Box(Modifier.fillMaxWidth(share.coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape).background(look.tint))
                }
                Spacer(Modifier.width(6.dp))
                Icon(Ic.Chat, null, Modifier.size(9.dp), tint = T.c.faint)
                Text(" ${compactNumber(a["sessions"].long)}", style = T.t.tiny, color = T.c.faint, maxLines = 1)
            }
        }
    }
}

/** The agents section of a usage page: top ones, the rest behind one fold. */
private fun androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope.agentsSection(
    agents: List<JsonObject>?, lc: ListCtx, open: Boolean, onOpen: () -> Unit, onAgent: (JsonObject) -> Unit,
) {
    if (agents.isNullOrEmpty()) return
    val top = tokenTotal(agents.first()["tokens"].obj).coerceAtLeast(1L).toFloat()
    val shown = if (open) agents else agents.take(AGENTS_SHOWN)
    item(key = "agents") { SectionMark(Ic.Agent, "Agents", agents.size, morph(lc.spec)) }
    items(shown.size, key = { "a" + shown[it]["agent"].text }) { i ->
        AgentRow(shown[i], tokenTotal(shown[i]["tokens"].obj) / top, morph(lc.spec)) { onAgent(shown[i]) }
    }
    if (!open && agents.size > AGENTS_SHOWN) item(key = "agents-more") {
        MoreChip(agents.size - AGENTS_SHOWN, morph(lc.spec), onOpen)
    }
}

private const val AGENTS_SHOWN = 6

/** A section's head: a small mark, a word, a count. */
@Composable
private fun SectionMark(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, n: Int?, modifier: Modifier) {
    Row(modifier.fillMaxWidth().padding(start = 14.dp, top = 6.dp, bottom = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(11.dp), tint = T.c.faint)
        Spacer(Modifier.width(5.dp))
        Text(text, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.faint, maxLines = 1)
        if (n != null) {
            Spacer(Modifier.width(4.dp))
            Text("$n", style = T.t.tiny, color = T.c.faint, maxLines = 1)
        }
    }
}

/** "+31": the rest of a list, one tap away. */
@Composable
private fun MoreChip(n: Int, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val press = rememberPress(0.94f)
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.pressScale(press).clip(CircleShape).background(T.c.surface)
                .semantics(mergeDescendants = true) { contentDescription = "$n more" }
                .pressClick(press) { Haptics.tick(ctx); onClick() }.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("+$n", style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.muted, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Icon(Ic.Down, null, Modifier.size(12.dp), tint = T.c.muted)
        }
    }
}

/** An agent's usage handed to its page (live, as read on the usage page it was opened from). */
class AgentUsageArgs(val agent: JsonObject, val label: String)

/** One agent: its tokens by kind (each priced), its cost, and the models it worked with. */
@Composable
fun AgentUsageScreen(args: AgentUsageArgs) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val a = args.agent
    val look = usageAgentLook(a["agent"].text)
    val models = agentModels(a)
    Prices.version
    val anyPrice = models.any { Prices.get(ctx, priceKey(it)).set }
    val priced = models.sumOf { Prices.get(ctx, priceKey(it)).cost(it["tokens"].obj) }
    ListScreen { lc ->
        item {
            Column(morph(lc.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(38.dp).clip(CircleShape).background(look.tint.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Icon(look.icon, null, Modifier.size(19.dp), tint = look.tint)
                }
                Spacer(Modifier.height(3.dp))
                Text(look.kind, style = T.t.title, color = T.c.text, maxLines = 1)
                Text(args.label, style = T.t.tiny, color = T.c.faint, maxLines = 1)
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(compactNumber(tokenTotal(a["tokens"].obj)), style = T.t.title.copy(fontWeight = FontWeight.SemiBold), color = look.tint, maxLines = 1)
                    Text(" tok", style = T.t.tiny, color = T.c.faint, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    Icon(Ic.Chat, null, Modifier.size(11.dp), tint = T.c.muted)
                    Text(" ${compactNumber(a["sessions"].long)}", style = T.t.small, color = T.c.muted, maxLines = 1)
                }
            }
        }
        item { TokenKinds(a["tokens"].obj, models, morph(lc.spec)) }
        item { CostCard(a["cost"].double, priced, anyPrice, morph(lc.spec)) { nav.go("prices") } }
        if (models.isNotEmpty()) {
            item { SectionMark(Ic.Model, "Models", models.size, morph(lc.spec)) }
            items(models.size, key = { "m$it" }) { i -> ModelRow(models[i], morph(lc.spec), sessions = true) { nav.go("price", PriceArgs(models[i])) } }
        }
    }
}

// ------------------------------------------------------------------- screen

/** All of it, as the book has it now: the days added up, and what is still to come (see [UsageBook]). */
private class AllUsage(val sum: JsonObject, val first: LocalDate?, val trouble: String, val retry: () -> Unit)

/** The usage book, brought up to date while a page that shows it is open; the sums follow as days come in. */
@Composable
private fun rememberUsage(): AllUsage {
    val app = LocalApp.current
    val book = app.usage
    var trouble by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick) {
        trouble = ""
        try {
            book.update()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            trouble = app.store.describe(e)
        }
    }
    val sum by remember { androidx.compose.runtime.derivedStateOf { io.ocwatch.app.data.sumUsage(book.days.values.toList()) } }
    val first by remember {
        androidx.compose.runtime.derivedStateOf { book.days.filterValues { it["steps"].long > 0 }.keys.minOrNull()?.let { d -> runCatching { LocalDate.parse(d) }.getOrNull() } }
    }
    return AllUsage(sum, first, trouble) { tick++ }
}

@Composable
fun StatsScreen() {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val book = app.usage
    val all = rememberUsage()
    val agents by androidx.compose.runtime.produceState<List<JsonObject>?>(ScreenCache.get("usageAgents")) {
        agentUsage(store)?.let { value = it; ScreenCache.put("usageAgents", it) }
    }
    val today = LocalDate.now()
    val dates = remember(today) { (27 downTo 0).map { today.minusDays(it.toLong()) } }
    var picked by rememberSaveable { mutableIntStateOf(dates.lastIndex) }
    var allAgents by rememberSaveable { mutableStateOf(false) }
    var allModels by rememberSaveable { mutableStateOf(false) }
    if (book.days.isEmpty()) {
        if (all.trouble.isEmpty()) Centered(title = "Usage", busy = true)
        else Centered(Ic.Warn, "Usage", all.trouble, action = "Try again", onAction = all.retry)
        return
    }
    val s = all.sum
    val days = dates.map { tokenTotal(book.days[it.toString()]["tokens"].obj) }
    val models = s["models"].arr.mapNotNull { it.obj }
    Prices.version
    val priced = models.sumOf { Prices.get(ctx, priceKey(it)).cost(it["tokens"].obj) }
    val anyPrice = models.any { Prices.get(ctx, priceKey(it)).set }
    val label = all.first?.let { "Since " + it.format(DateTimeFormatter.ofPattern("MMM d", Locale.US)) } ?: "All time"
    // The first time, every day there ever was is asked for, one after another: the figures grow, and this says so.
    val counting = book.left > 1
    val head = JsonObject(s + io.ocwatch.app.net.jsonOf("sessions" to agents.orEmpty().sumOf { it["sessions"].long }))
    ListScreen { lc ->
        item(key = "head") { UsageHead(if (counting) "Adding up · ${book.left} days to go" else label, s["tokens"].obj, head, morph(lc.spec)) }
        item(key = "kinds") { TokenKinds(s["tokens"].obj, models, morph(lc.spec)) }
        item(key = "cost") { CostCard(s["cost"].double, priced, anyPrice, morph(lc.spec)) { nav.go("prices") } }
        agentsSection(agents, lc, allAgents, { allAgents = true }) { nav.go("usageAgent", AgentUsageArgs(it, label)) }
        item(key = "days") { SectionMark(Ic.Chart, "28 days", null, morph(lc.spec)) }
        item(key = "chart") {
            Column(reading(lc).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(T.c.surface).padding(horizontal = 10.dp, vertical = 8.dp)) {
                // The day picked: its name and tokens; tap (or the arrow) for that day's details.
                val d = dates[picked]
                val press = rememberPress(0.95f)
                Row(
                    Modifier.fillMaxWidth().pressScale(press).clip(CircleShape)
                        .pressClick(press) { Haptics.tick(ctx); nav.go("usageDay", d.toString()) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (d == today) "Today" else d.format(DAY_LABEL), style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1)
                    Spacer(Modifier.width(6.dp))
                    Text("${compactNumber(days[picked])} tok", style = T.t.tiny, color = T.c.accent, maxLines = 1, modifier = Modifier.weight(1f))
                    Icon(Ic.Forward, "Open this day", Modifier.size(13.dp), tint = T.c.muted)
                }
                Spacer(Modifier.height(4.dp))
                DayBars(days, picked, onPick = { picked = it }, onOpen = { nav.go("usageDay", dates[it].toString()) })
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    Text(dates.first().format(DateTimeFormatter.ofPattern("M/d")), style = T.t.tiny, color = T.c.faint, modifier = Modifier.weight(1f))
                    Text("Today", style = T.t.tiny, color = T.c.faint)
                }
            }
        }
        if (models.isNotEmpty()) {
            item(key = "models") { SectionMark(Ic.Model, "Models", models.size, morph(lc.spec)) }
            val shown = if (allModels) models else models.take(MODELS_SHOWN)
            items(shown.size, key = { "m" + priceKey(shown[it]) + it }) { i -> ModelRow(shown[i], morph(lc.spec)) { nav.go("price", PriceArgs(shown[i])) } }
            if (!allModels && models.size > MODELS_SHOWN) item(key = "models-more") { MoreChip(models.size - MODELS_SHOWN, morph(lc.spec)) { allModels = true } }
        }
        if (all.trouble.isNotEmpty()) item(key = "trouble") { Item(all.trouble, icon = Ic.Refresh, tint = T.c.yellow, modifier = morph(lc.spec), onClick = all.retry) }
    }
}

private const val MODELS_SHOWN = 5

/**
 * What it cost: what OpenCode recorded, and (once prices are set) what the wearer's prices make of the same tokens,
 * side by side. Tap: the prices.
 */
@Composable
private fun CostCard(reported: Double, priced: Double, anyPrice: Boolean, modifier: Modifier, onPrices: () -> Unit) {
    val ctx = LocalContext.current
    val press = rememberPress()
    Column(
        modifier.fillMaxWidth().pressScale(press).clip(RoundedCornerShape(18.dp)).background(T.c.surface)
            .semantics(mergeDescendants = true) { contentDescription = "Cost ${money(reported)} recorded" + if (anyPrice) ", ${money(priced)} at your prices" else ". Set prices" }
            .pressClick(press) { Haptics.tick(ctx); onPrices() }.padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            CostFigure("Recorded", reported, T.c.text, Modifier.weight(1f), icon = Ic.Chart)
            CostFigure("Your prices", if (anyPrice) priced else null, T.c.accent, Modifier.weight(1f), icon = Ic.Pencil)
        }
    }
}

@Composable
private fun CostFigure(label: String, value: Double?, color: Color, modifier: Modifier, unset: String = "Tap to set", icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    Column(modifier) {
        Text(if (value == null) "—" else money(value), style = T.t.title.copy(fontWeight = FontWeight.SemiBold), color = if (value == null) T.c.faint else color, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { Icon(icon, null, Modifier.size(9.dp), tint = T.c.faint); Spacer(Modifier.width(3.dp)) }
            Text(if (value == null) unset else label, style = T.t.tiny, color = T.c.muted, maxLines = 1)
        }
    }
}

/**
 * The 28 days as bars one can pick: a tap picks a day (a tap on the picked one opens it), a drag runs across them
 * with a tick per day. The picked bar is lit, the others dimmed; days without work are a faint stub.
 */
@Composable
private fun DayBars(values: List<Long>, picked: Int, onPick: (Int) -> Unit, onOpen: (Int) -> Unit, height: Dp = 58.dp) {
    val ctx = LocalContext.current
    val color = T.c.accent
    val dim = T.c.accentDim
    val max = (values.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
    val n = values.size
    fun indexAt(x: Float, width: Float) = (x / width * n).toInt().coerceIn(0, n - 1)
    val current by androidx.compose.runtime.rememberUpdatedState(picked)
    Canvas(
        Modifier.fillMaxWidth().height(height).edgeBackOnly()
            .semantics { contentDescription = "Last 28 days. Picked: ${compactNumber(values[picked])} tokens" }
            .pointerInput(n) {
                detectTapGestures { p ->
                    val i = indexAt(p.x, size.width.toFloat())
                    if (i == current) onOpen(i) else { Haptics.tick(ctx); onPick(i) }
                }
            }
            .pointerInput(n) {
                detectHorizontalDragGestures { change, _ ->
                    val i = indexAt(change.position.x, size.width.toFloat())
                    if (i != current) { Haptics.tick(ctx); onPick(i) }
                    change.consume()
                }
            },
    ) {
        val gap = 2.dp.toPx()
        val bw = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1f)
        values.forEachIndexed { i, v ->
            val h = (size.height * (v / max)).coerceAtLeast(if (v > 0) 3.dp.toPx() else 1.5f)
            val c = when {
                i == picked -> color
                v > 0 -> color.copy(alpha = 0.38f)
                else -> dim.copy(alpha = 0.5f)
            }
            drawRoundRect(c, Offset(i * (bw + gap), size.height - h), Size(bw, h), CornerRadius(bw / 2.5f))
        }
        // The picked day is marked under its bar too, so it shows even when it had no work.
        val x = picked * (bw + gap) + bw / 2
        drawCircle(color, 1.6.dp.toPx(), Offset(x, size.height - 0.5f))
    }
}

// ---------------------------------------------------------------------- day

/** One day: all its tokens by kind, cost, agents and models; ‹ › go to the day before or after. */
@Composable
fun UsageDayScreen(date: String) {
    val store = LocalApp.current.store
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val today = LocalDate.now()
    var day by rememberSaveable { mutableStateOf(runCatching { LocalDate.parse(date) }.getOrDefault(today).toString()) }
    var allAgents by rememberSaveable(day) { mutableStateOf(false) }
    val d = LocalDate.parse(day)
    val zone = ZoneId.systemDefault()
    val from = d.atStartOfDay(zone).toInstant().toEpochMilli()
    val to = d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val book = LocalApp.current.usage
    Loaded("day$day", d.format(DAY_TITLE), load = {
        kotlinx.coroutines.coroutineScope {
            val agents = async { agentUsage(store, from, to) }
            val s = book.day(d, zone)
            s to agents.await()
        }
    }) { (s, agents), _ ->
        val models = s["models"].arr.mapNotNull { it.obj }.sortedByDescending { tokenTotal(it["tokens"].obj) }
        Prices.version
        val priced = models.sumOf { Prices.get(ctx, priceKey(it)).cost(it["tokens"].obj) }
        val anyPrice = models.any { Prices.get(ctx, priceKey(it)).set }
        val calls = s.path("tools", "totals", "calls").long
        val failed = s.path("tools", "totals", "failed").long
        val label = if (d == today) "Today" else d.format(DAY_LABEL)
        ListScreen { lc ->
            item {
                // In from the sides: this high up on the dial the rim cut the arrows' outer edges off.
                Row(morph(lc.spec).fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    RoundAction(Ic.Back, size = 30.dp, description = "The day before", container = T.c.surface, tint = T.c.muted) { day = d.minusDays(1).toString() }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (d == today) "Today" else d.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)), style = T.t.tiny, color = T.c.muted, maxLines = 1)
                        Text(d.format(DateTimeFormatter.ofPattern("MMM d", Locale.US)), style = T.t.title, color = T.c.text, maxLines = 1)
                    }
                    RoundAction(Ic.Forward, size = 30.dp, description = "The day after", container = if (d < today) T.c.surface else Color.Transparent, tint = if (d < today) T.c.muted else T.c.faint) {
                        if (d < today) day = d.plusDays(1).toString()
                    }
                }
            }
            if (s["steps"].long == 0L && s["sessions"].long == 0L) {
                item { Text("No work that day", style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = morph(lc.spec).fillMaxWidth().padding(8.dp)) }
                return@ListScreen
            }
            item { UsageHead("", s["tokens"].obj, s, morph(lc.spec)) }
            item { TokenKinds(s["tokens"].obj, models, morph(lc.spec)) }
            item { CostCard(s["cost"].double, priced, anyPrice, morph(lc.spec)) { nav.go("prices") } }
            agentsSection(agents, lc, allAgents, { allAgents = true }) { nav.go("usageAgent", AgentUsageArgs(it, label)) }
            if (models.isNotEmpty()) {
                item { SectionMark(Ic.Model, "Models", models.size, morph(lc.spec)) }
                items(models.size, key = { "m$it" }) { i -> ModelRow(models[i], morph(lc.spec)) { nav.go("price", PriceArgs(models[i])) } }
            }
            if (calls > 0) {
                item { SectionMark(Ic.Wrench, "Tool calls", null, morph(lc.spec)) }
                item { ShareBar(listOf(Triple("Done", calls - failed, T.c.green), Triple("Failed", failed, T.c.red)), reading(lc)) }
            }
        }
    }
}

/** A model's line: its name, its work, and its cost (recorded, and at the wearer's price when one is set). */
@Composable
private fun ModelRow(m: JsonObject, modifier: Modifier, sessions: Boolean = false, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val price = Prices.get(ctx, priceKey(m))
    val reported = m["cost"].double
    val tokens = m["tokens"].obj
    val press = rememberPress()
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(press).clip(RoundedCornerShape(22.dp)).background(T.c.surface)
            .pressClick(press) { Haptics.tick(ctx); onClick() }.padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(modelName(m), style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(compactNumber(tokenTotal(tokens)), style = T.t.tiny, color = T.c.muted, maxLines = 1)
                Text(" tok", style = T.t.tiny, color = T.c.faint, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Icon(if (sessions) Ic.Chat else Ic.Bolt, null, Modifier.size(9.dp), tint = T.c.faint)
                Text(" " + compactNumber(if (sessions) m["sessions"].long else m["steps"].long), style = T.t.tiny, color = T.c.faint, maxLines = 1)
            }
        }
        Spacer(Modifier.width(6.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(money(reported), style = T.t.small, color = if (reported > 0) T.c.text else T.c.faint, maxLines = 1)
            if (price.set) Text(money(price.cost(tokens)), style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.accent, maxLines = 1)
            else Icon(Ic.Pencil, "Set its price", Modifier.size(11.dp), tint = T.c.faint)
        }
    }
}

// ------------------------------------------------------------------- prices

/** A model's usage handed to its price page (live: what it is priced against). */
class PriceArgs(val model: JsonObject)

/** Every model used, the most first, with its price; tap one to set it. */
@Composable
fun PricesScreen() {
    val nav = LocalNav.current
    val all = rememberUsage()
    val models = all.sum["models"].arr.mapNotNull { it.obj }
    if (models.isEmpty()) {
        if (all.trouble.isEmpty()) Centered(title = "Prices", busy = true)
        else Centered(Ic.Warn, "Prices", all.trouble, action = "Try again", onAction = all.retry)
        return
    }
    ListScreen { lc ->
        item { Heading("Prices", sub = "Per million tokens", modifier = morph(lc.spec)) }
        items(models.size, key = { priceKey(models[it]) + it }) { i -> ModelRow(models[i], morph(lc.spec)) { nav.go("price", PriceArgs(models[i])) } }
    }
}

/**
 * One model's prices: input, output (thinking counts as output), cache read, cache write, each tapped to type a
 * number. What its tokens cost at these prices shows live under the ones OpenCode recorded, to check one by the other.
 */
@Composable
fun PriceScreen(args: PriceArgs) {
    val ctx = LocalContext.current
    val m = args.model
    val key = priceKey(m)
    Prices.version
    val price = Prices.get(ctx, key)
    val tokens = m["tokens"].obj
    val reported = m["cost"].double
    var editing by rememberSaveable { mutableStateOf("") }
    val input = rememberTextInput { text ->
        val v = text.trim().removePrefix("$").replace(',', '.').toDoubleOrNull()
        if (v == null || v < 0 || v > 100_000) { io.ocwatch.app.App.instance.store.toast("Not a price: $text"); return@rememberTextInput }
        val now = Prices.get(ctx, key)
        Prices.put(ctx, key, when (editing) {
            "in" -> now.copy(input = v)
            "out" -> now.copy(output = v)
            "read" -> now.copy(cacheRead = v)
            else -> now.copy(cacheWrite = v)
        })
    }
    ListScreen { lc ->
        item { Heading(modelName(m), sub = m.path("model", "providerID").text, modifier = morph(lc.spec)) }
        item {
            Row(morph(lc.spec).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(T.c.surface).padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.Bottom) {
                CostFigure("Recorded", reported, T.c.text, Modifier.weight(1f))
                CostFigure("Your prices", if (price.set) price.cost(tokens) else null, T.c.accent, Modifier.weight(1f), unset = "Not set")
            }
        }
        val rows = listOf(
            Triple("in", "Input", price.input to tokens["input"].long),
            Triple("out", "Output", price.output to (tokens["output"].long + tokens["reasoning"].long)),
            Triple("read", "Cache read", price.cacheRead to tokens.path("cache", "read").long),
            Triple("write", "Cache write", price.cacheWrite to tokens.path("cache", "write").long),
        )
        items(rows.size, key = { rows[it].first }) { i ->
            val (id, label, pt) = rows[i]
            val (p, t) = pt
            PriceRow(label, p, t, morph(lc.spec)) {
                editing = id
                input("$label · $ per million", if (p > 0) trimNumber(p) else null)
            }
        }
        item { Text("Thinking counts as output", style = T.t.tiny, color = T.c.faint, textAlign = TextAlign.Center, modifier = morph(lc.spec).fillMaxWidth()) }
        if (price.set) item { Item("Clear the prices", icon = Ic.Trash, tint = T.c.red, modifier = morph(lc.spec)) { Prices.put(ctx, key, Price()) } }
    }
}

@Composable
private fun PriceRow(label: String, price: Double, tokens: Long, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val press = rememberPress()
    val c by animateColorAsState(if (price > 0) T.c.accent else T.c.faint, tween(220), label = "price")
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(press).clip(RoundedCornerShape(22.dp)).background(T.c.surface)
            .pressClick(press) { Haptics.tick(ctx); onClick() }.padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1)
            Text("${compactNumber(tokens)} tok" + if (price > 0) " · ${money(price * tokens / 1_000_000.0)}" else "", style = T.t.tiny, color = T.c.muted, maxLines = 1)
        }
        Box(
            Modifier.clip(CircleShape).background(c.copy(alpha = 0.14f)).border(1.dp, c.copy(alpha = 0.35f), CircleShape).padding(horizontal = 9.dp, vertical = 3.dp),
        ) { Text(if (price > 0) "$" + trimNumber(price) else "Set", style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = c, maxLines = 1) }
    }
}

/** 3, 0.3, 1.25 — no trailing zeros. */
internal fun trimNumber(v: Double): String = java.math.BigDecimal(v).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
