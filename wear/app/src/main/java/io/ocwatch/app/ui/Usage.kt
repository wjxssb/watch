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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
    m.path("model", "id").text + m.path("model", "variant").text.let { v -> if (v.isEmpty()) "" else " · $v" }

/** Dollars, short: $0.42, $12.3, $1.2k. */
internal fun money(v: Double): String = when {
    v == 0.0 -> "$0"
    v < 0.01 -> "<$0.01"
    v < 100 -> String.format(Locale.US, "$%.2f", v)
    v < 10_000 -> String.format(Locale.US, "$%.0f", v)
    else -> String.format(Locale.US, "$%.1fk", v / 1000)
}

// -------------------------------------------------------------------- query

/** OpenCode's usage numbers, by this watch's calendar (days were UTC days before: after 4 pm "today" was tomorrow). */
internal suspend fun usage(store: Store, from: Long? = null, to: Long? = null): JsonObject =
    store.api.data(
        "/api/experimental/session/stats",
        mapOf("timezone" to ZoneId.systemDefault().id, "from" to from?.toString(), "to" to to?.toString()),
    ).obj ?: JsonObject(emptyMap())

private val DAY_LABEL = DateTimeFormatter.ofPattern("EEE M/d", Locale.US)
private val DAY_TITLE = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US)

// ------------------------------------------------------------------- screen

@Composable
fun StatsScreen() {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    Loaded("stats", "Usage", load = { usage(store) }) { s, _ ->
        val today = LocalDate.now()
        val byDate = s["activity"].arr.mapNotNull { it.obj }.associate { it["date"].text to it["steps"].long }
        val dates = (27 downTo 0).map { today.minusDays(it.toLong()) }
        val days = dates.map { byDate[it.toString()] ?: 0L }
        var picked by rememberSaveable { mutableIntStateOf(dates.lastIndex) }
        val models = s["models"].arr.mapNotNull { it.obj }.sortedByDescending { it["steps"].long }
        val palette = listOf(T.c.accent, T.c.blue, T.c.purple, T.c.green, T.c.yellow)
        val shares = models.take(4).mapIndexed { i, m -> Triple(modelName(m), m["steps"].long, palette[i]) } +
            (if (models.size > 4) listOf(Triple("${models.size - 4} more", models.drop(4).sumOf { it["steps"].long }, T.c.faint)) else emptyList())
        val calls = s.path("tools", "totals", "calls").long.coerceAtLeast(1)
        val failed = s.path("tools", "totals", "failed").long
        Prices.version
        val priced = models.sumOf { Prices.get(ctx, priceKey(it)).cost(it["tokens"].obj) }
        val anyPrice = models.any { Prices.get(ctx, priceKey(it)).set }
        ListScreen { lc ->
            item {
                Column(morph(lc.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Streak", style = T.t.tiny, color = T.c.muted)
                    Text("${s["streak"].long} d", style = T.t.display, color = T.c.accent)
                    Text("Active ${s["activeDays"].long} d", style = T.t.tiny, color = T.c.muted)
                }
            }
            item {
                Column(reading(lc).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(T.c.surface).padding(horizontal = 10.dp, vertical = 8.dp)) {
                    // The day picked: its name and steps; tap (or the arrow) for that day's details.
                    val d = dates[picked]
                    val press = rememberPress(0.95f)
                    Row(
                        Modifier.fillMaxWidth().pressScale(press).clip(CircleShape)
                            .pressClick(press) { Haptics.tick(ctx); nav.go("usageDay", d.toString()) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (d == today) "Today" else d.format(DAY_LABEL), style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1)
                        Spacer(Modifier.width(6.dp))
                        Text("${compactNumber(days[picked])} steps", style = T.t.tiny, color = T.c.accent, maxLines = 1, modifier = Modifier.weight(1f))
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
            item { Totals(s, morph(lc.spec)) }
            item { CostCard(s["cost"].double, priced, anyPrice, morph(lc.spec)) { nav.go("prices") } }
            if (shares.isNotEmpty()) {
                item { Section("Work per model", morph(lc.spec)) }
                item { ShareBar(shares, reading(lc)) }
            }
            item { Section("Tool calls", morph(lc.spec)) }
            item { ShareBar(listOf(Triple("Done", calls - failed, T.c.green), Triple("Failed", failed, T.c.red)), reading(lc)) }
            item { Section("Token", morph(lc.spec)) }
            item { TokenBar(s["tokens"].obj, reading(lc)) }
        }
    }
}

/** Sessions, messages, subagents: three marks and their numbers. */
@Composable
private fun Totals(s: JsonObject, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        for ((icon, value, label) in listOf(Triple(Ic.Chat, s["sessions"].long, "Sessions"), Triple(Ic.Send, s["prompts"].long, "Messages"), Triple(Ic.Agent, s["subagents"].long, "Subagents"))) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, Modifier.size(15.dp), tint = T.c.accent)
                Text(compactNumber(value), style = T.t.title, color = T.c.text)
                Text(label, style = T.t.tiny, color = T.c.muted)
            }
        }
    }
}

@Composable
private fun TokenBar(t: JsonObject?, modifier: Modifier) {
    ShareBar(
        listOf(
            Triple("Cache read ${compactNumber(t.path("cache", "read").long)}", t.path("cache", "read").long, T.c.blue),
            Triple("In ${compactNumber(t["input"].long)}", t["input"].long, T.c.purple),
            Triple("Out ${compactNumber(t["output"].long)}", t["output"].long, T.c.accent),
            Triple("Thinking ${compactNumber(t["reasoning"].long)}", t["reasoning"].long, T.c.yellow),
        ),
        modifier,
    )
}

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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Chart, null, Modifier.size(13.dp), tint = T.c.muted)
            Spacer(Modifier.width(5.dp))
            Text("Cost", style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, modifier = Modifier.weight(1f))
            Icon(Ic.Pencil, "Set prices", Modifier.size(12.dp), tint = T.c.muted)
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            CostFigure("Recorded", reported, T.c.text, Modifier.weight(1f))
            CostFigure("Your prices", if (anyPrice) priced else null, T.c.accent, Modifier.weight(1f))
        }
    }
}

@Composable
private fun CostFigure(label: String, value: Double?, color: Color, modifier: Modifier, unset: String = "Tap to set") {
    Column(modifier) {
        Text(if (value == null) "—" else money(value), style = T.t.title.copy(fontWeight = FontWeight.SemiBold), color = if (value == null) T.c.faint else color, maxLines = 1)
        Text(if (value == null) unset else label, style = T.t.tiny, color = T.c.muted, maxLines = 1)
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
            .semantics { contentDescription = "Last 28 days. Picked: ${values[picked]} steps" }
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
        drawCircle(color, 1.6.dp.toPx(), Offset(x, size.height + 0f - 0.5f))
    }
}

// ---------------------------------------------------------------------- day

/** One day: its work, models, tokens and cost; ‹ › go to the day before or after without going back. */
@Composable
fun UsageDayScreen(date: String) {
    val store = LocalApp.current.store
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val today = LocalDate.now()
    var day by rememberSaveable { mutableStateOf(runCatching { LocalDate.parse(date) }.getOrDefault(today).toString()) }
    val d = LocalDate.parse(day)
    val zone = ZoneId.systemDefault()
    Loaded("day$day", d.format(DAY_TITLE), load = {
        usage(store, d.atStartOfDay(zone).toInstant().toEpochMilli(), d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
    }) { s, _ ->
        val models = s["models"].arr.mapNotNull { it.obj }.sortedByDescending { it["steps"].long }
        Prices.version
        val priced = models.sumOf { Prices.get(ctx, priceKey(it)).cost(it["tokens"].obj) }
        val anyPrice = models.any { Prices.get(ctx, priceKey(it)).set }
        val calls = s.path("tools", "totals", "calls").long
        val failed = s.path("tools", "totals", "failed").long
        ListScreen { lc ->
            item {
                Row(morph(lc.spec).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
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
            item {
                Column(morph(lc.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(compactNumber(s["steps"].long), style = T.t.display, color = if (s["steps"].long > 0) T.c.accent else T.c.faint)
                    Text("steps", style = T.t.tiny, color = T.c.muted)
                }
            }
            if (s["steps"].long == 0L && s["sessions"].long == 0L) {
                item { Text("No work that day", style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = morph(lc.spec).fillMaxWidth().padding(8.dp)) }
                return@ListScreen
            }
            item { Totals(s, morph(lc.spec)) }
            item { CostCard(s["cost"].double, priced, anyPrice, morph(lc.spec)) { nav.go("prices") } }
            if (models.isNotEmpty()) {
                item { Section("Models", morph(lc.spec)) }
                items(models.size, key = { "m$it" }) { i -> ModelRow(models[i], morph(lc.spec)) { nav.go("price", PriceArgs(models[i])) } }
            }
            if (calls > 0) {
                item { Section("Tool calls", morph(lc.spec)) }
                item { ShareBar(listOf(Triple("Done", calls - failed, T.c.green), Triple("Failed", failed, T.c.red)), reading(lc)) }
            }
            item { Section("Token", morph(lc.spec)) }
            item { TokenBar(s["tokens"].obj, reading(lc)) }
        }
    }
}

/** A model's line: its name, its work, and its cost (recorded, and at the wearer's price when one is set). */
@Composable
private fun ModelRow(m: JsonObject, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val price = Prices.get(ctx, priceKey(m))
    val reported = m["cost"].double
    val tokens = m["tokens"].obj
    val total = tokens["input"].long + tokens["output"].long + tokens["reasoning"].long + tokens.path("cache", "read").long + tokens.path("cache", "write").long
    val press = rememberPress()
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(press).clip(RoundedCornerShape(22.dp)).background(T.c.surface)
            .pressClick(press) { Haptics.tick(ctx); onClick() }.padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(modelName(m), style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${compactNumber(m["steps"].long)} steps · ${compactNumber(total)} tok", style = T.t.tiny, color = T.c.muted, maxLines = 1)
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

/** Every model of the last 28 days with its price; tap one to set it. */
@Composable
fun PricesScreen() {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("stats", "Prices", load = { usage(store) }) { s, _ ->
        val models = s["models"].arr.mapNotNull { it.obj }.sortedByDescending { it["steps"].long }
        ListScreen { lc ->
            item { Heading("Prices", sub = "Per million tokens · last 28 days", modifier = morph(lc.spec)) }
            items(models.size, key = { priceKey(models[it]) + it }) { i -> ModelRow(models[i], morph(lc.spec)) { nav.go("price", PriceArgs(models[i])) } }
        }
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
