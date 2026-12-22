package io.ocwatch.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import io.ocwatch.app.net.LenientJson
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * What OpenCode used, day by day, kept on the watch.
 *
 * Asked for all of it at once, OpenCode reads every message it ever stored and answers nobody while it does: 13 s for
 * four months of work, every time the page was opened, with every other page (and every program on the PC) waiting
 * (measured 2026-12-21). One day takes it a moment. A day that is over no longer changes, so each is asked for once;
 * opening the page again asks only for today, and for yesterday, whose last turns may have run past midnight.
 */
class UsageBook(
    private val file: File,
    /** Which PC the numbers are of: another one starts a new book. */
    private val owner: () -> String,
    /** When the oldest conversation was made (0: there is none). */
    private val oldest: suspend () -> Long,
    /** What was used between two times, as OpenCode's own statistics give it. */
    private val ask: suspend (from: Long, to: Long) -> JsonObject,
) {
    /** Each day asked for ("2026-12-21"), with when it was asked ("at"). */
    val days = mutableStateMapOf<String, JsonObject>()
    /** How many days are still to be asked for, of how many (0 of 0: up to date). */
    var left by mutableIntStateOf(0)
        private set
    var span by mutableIntStateOf(0)
        private set

    private val one = Mutex()
    private var readFor: String? = null
    private var readZone: ZoneId? = null

    private fun begin(d: LocalDate, zone: ZoneId) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    /** What was kept for this PC and this time zone; anything else belongs to another book and is put aside. */
    private suspend fun read(zone: ZoneId) {
        val pc = owner()
        if (readFor == pc && readZone == zone) return
        val kept = withContext(Dispatchers.IO) { runCatching { LenientJson.parseToJsonElement(file.readText()).obj }.getOrNull() }
        days.clear()
        if (kept["pc"].text == pc && kept["zone"].text == zone.id) kept["days"].obj?.forEach { (d, v) -> v.obj?.let { days[d] = it } }
        readFor = pc; readZone = zone
    }

    private suspend fun write(zone: ZoneId) {
        val all = JsonObject(days.toMap() as Map<String, JsonElement>)
        val text = jsonOf("pc" to readFor.orEmpty(), "zone" to zone.id, "days" to all).toString()
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching {
                val next = File(file.path + ".new")
                next.writeText(text)
                next.renameTo(file)
            }
        }
    }

    /** Brings the book up to date, the newest day first. Cut off (the page was left), it keeps what it has. */
    suspend fun update(today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()) = one.withLock {
        read(zone)
        val first = oldest().takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today
        val due = daysDue(days.mapValues { it.value["at"].long }, first, today, zone)
        span = java.time.temporal.ChronoUnit.DAYS.between(first, today).toInt() + 1
        left = due.size
        var unsaved = 0
        try {
            for (d in due) {
                val t = System.currentTimeMillis()
                days[d.toString()] = kept(ask(begin(d, zone), begin(d.plusDays(1), zone)), at = System.currentTimeMillis())
                left--
                if (++unsaved >= 10) { write(zone); unsaved = 0 }
                // As long a rest as the asking took: whatever the PC is at goes on in between.
                if (left > 0) delay((System.currentTimeMillis() - t).coerceIn(15, 400))
            }
        } finally {
            left = 0
            if (unsaved > 0) write(zone)
        }
    }

    /** One day's numbers: as kept when that day is over and settled, else asked for now. */
    suspend fun day(d: LocalDate, zone: ZoneId = ZoneId.systemDefault()): JsonObject {
        // Not behind the filling of the whole book, once it is this PC's.
        if (readFor != owner() || readZone != zone) one.withLock { read(zone) }
        val had = days[d.toString()]
        if (had != null && settled(d, had["at"].long, zone)) return had
        val now = kept(ask(begin(d, zone), begin(d.plusDays(1), zone)), at = System.currentTimeMillis())
        days[d.toString()] = now
        return now
    }

    /** Another PC, or none: this one's numbers are not to be shown for it. */
    fun forget() {
        days.clear(); readFor = null; left = 0; span = 0
        file.delete()
    }

    companion object {
        /** Whether a day asked for at [at] can no longer change: a whole day had passed since it ended. */
        internal fun settled(d: LocalDate, at: Long, zone: ZoneId): Boolean =
            at >= d.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()

        /** The days still to be asked for, newest first: those never asked for, and those asked before they settled. */
        internal fun daysDue(asked: Map<String, Long>, first: LocalDate, today: LocalDate, zone: ZoneId): List<LocalDate> {
            if (first > today) return listOf(today)
            return generateSequence(today) { it.minusDays(1) }.takeWhile { it >= first }
                .filter { d -> asked[d.toString()].let { it == null || !settled(d, it, zone) } }.toList()
        }

        /** What the pages show of a day's statistics (its hours, its tools by name and the like stay out). */
        private fun kept(s: JsonObject, at: Long): JsonObject {
            if (s["steps"].long == 0L && s["sessions"].long == 0L && s["prompts"].long == 0L) return jsonOf("at" to at)
            return jsonOf(
                "at" to at, "steps" to s["steps"], "prompts" to s["prompts"], "sessions" to s["sessions"], "subagents" to s["subagents"],
                "tokens" to s["tokens"], "cost" to s["cost"], "models" to s["models"],
                "tools" to mapOf("totals" to mapOf("calls" to s.path("tools", "totals", "calls").long, "failed" to s.path("tools", "totals", "failed").long)),
            )
        }
    }
}

/**
 * Days added up, in the shape of one: tokens by kind, cost, prompts, steps, and each model's own (one per provider,
 * model and thinking level). Sessions are left out: one worked in on three days is in all three, and is still one.
 */
internal fun sumUsage(days: Collection<JsonObject>): JsonObject {
    class Sum(val model: JsonElement?) {
        var input = 0L; var output = 0L; var reasoning = 0L; var read = 0L; var write = 0L; var cost = 0.0; var steps = 0L
        fun add(o: JsonObject) {
            val t = o["tokens"]
            input += t["input"].long; output += t["output"].long; reasoning += t["reasoning"].long
            read += t.path("cache", "read").long; write += t.path("cache", "write").long
            cost += o["cost"].double; steps += o["steps"].long
        }
        fun json(): JsonObject = jsonOf(
            "model" to model, "steps" to steps, "cost" to cost,
            "tokens" to mapOf("input" to input, "output" to output, "reasoning" to reasoning, "cache" to mapOf("read" to read, "write" to write)),
        )
        val tokens get() = input + output + reasoning + read + write
    }
    val all = Sum(null)
    var prompts = 0L
    val models = LinkedHashMap<String, Sum>()
    for (d in days) {
        all.add(d); prompts += d["prompts"].long
        for (m in d["models"].arr.mapNotNull { it.obj }) {
            // "default" is how a model without a thinking level of its own is written at times: the same model.
            val key = listOf("providerID", "id", "variant").joinToString("\u0000") { m.path("model", it).text.takeIf { v -> v != "default" }.orEmpty() }
            models.getOrPut(key) { Sum(m["model"]) }.add(m)
        }
    }
    return JsonObject(all.json() + jsonOf("prompts" to prompts, "models" to JsonArray(models.values.sortedByDescending { it.tokens }.map { it.json() })))
}
